package io.github.huai_tian.behaveyourself.shizuku

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import io.github.huai_tian.behaveyourself.core.RawPrivacySnapshot
import io.github.huai_tian.behaveyourself.core.SensorType
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal sealed class PipeReadResult {
    data class Success(val text: String) : PipeReadResult()
    data object Truncated : PipeReadResult()
    data class IoError(val cause: Throwable) : PipeReadResult()
}

/**
 * Direct, zero-process Shizuku Binder client using official ShizukuBinderWrapper
 * and standard public IBinder DUMP_TRANSACTION / SHELL_COMMAND_TRANSACTION.
 *
 * Propagates all pipe I/O failures so partial streams are never treated as healthy output.
 */
object ShizukuShellClient {

    // Standard Android IBinder.SHELL_COMMAND_TRANSACTION ('_' 'C' 'M' 'D')
    private const val SHELL_COMMAND_TRANSACTION = 0x5f434d44
    private const val MAX_OUTPUT_BYTES = 512 * 1024
    private const val IO_JOIN_TIMEOUT_MS = 3_000L
    private const val RESULT_WAIT_TIMEOUT_MS = 2_000L

    private const val EXIT_INVALID_ARG = -2

    fun isAuthorized(): Boolean =
        runCatching {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    /**
     * Requests Shizuku permission strictly based on live binder + permission check.
     * Returns true only when a permission prompt was actually requested.
     */
    fun requestPermissionIfNeeded(requestCode: Int): Boolean =
        runCatching {
            if (!Shizuku.pingBinder()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return false
            Shizuku.requestPermission(requestCode)
            true
        }.getOrDefault(false)

    fun queryUsersAndPrivacyDump(): Result<RawPrivacySnapshot> = runCatching {
        check(isAuthorized()) { "Shizuku unauthorized" }
        val (usersExit, usersOut) = runShellCommand(
            serviceName = "package",
            args = arrayOf("list", "users")
        )
        val (dumpExit, dumpOut) = runDump(serviceName = "sensor_privacy")
        RawPrivacySnapshot(
            usersExitCode = usersExit,
            usersOutput = usersOut,
            dumpExitCode = dumpExit,
            dumpOutput = dumpOut
        )
    }

    fun setSensorPrivacy(userId: Int, sensor: SensorType, block: Boolean): Result<Int> =
        runCatching {
            check(isAuthorized()) { "Shizuku unauthorized" }
            if (userId < 0) return@runCatching EXIT_INVALID_ARG
            val sensorArg = when (sensor) {
                SensorType.MICROPHONE -> "microphone"
                SensorType.CAMERA -> "camera"
            }
            val action = if (block) "enable" else "disable"
            val (exitCode, _) = runShellCommand(
                serviceName = "sensor_privacy",
                args = arrayOf(action, userId.toString(), sensorArg)
            )
            exitCode
        }

    internal fun readBoundedStream(input: InputStream, maxBytes: Int = MAX_OUTPUT_BYTES): PipeReadResult {
        val output = ByteArrayOutputStream()
        var truncated = false
        return try {
            input.use { stream ->
                val chunk = ByteArray(4096)
                while (true) {
                    val read = stream.read(chunk)
                    if (read <= 0) break
                    val remaining = maxBytes - output.size()
                    if (remaining > 0) {
                        output.write(chunk, 0, minOf(read, remaining))
                    }
                    if (output.size() >= maxBytes && read > remaining) {
                        truncated = true
                    }
                }
            }
            if (truncated) {
                PipeReadResult.Truncated
            } else {
                PipeReadResult.Success(output.toString(StandardCharsets.UTF_8.name()))
            }
        } catch (t: Throwable) {
            PipeReadResult.IoError(t)
        }
    }

    private fun runDump(serviceName: String): Pair<Int, String> {
        val rawBinder = SystemServiceHelper.getSystemService(serviceName)
            ?: throw IllegalStateException("System service not found: $serviceName")
        val wrapped = ShizukuBinderWrapper(rawBinder)
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        val readResultRef = AtomicReference<PipeReadResult?>()
        val reader = startPipeReader(readEnd, readResultRef)

        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeFileDescriptor(writeEnd.fileDescriptor)
            data.writeStringArray(emptyArray())
            val ok = wrapped.transact(IBinder.DUMP_TRANSACTION, data, reply, 0)
            if (!ok) {
                throw IllegalStateException("DUMP_TRANSACTION failed for $serviceName")
            }
            reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
            runCatching { writeEnd.close() }
        }

        runCatching { reader.join(IO_JOIN_TIMEOUT_MS) }
        runCatching { readEnd.close() }
        if (reader.isAlive) {
            throw IllegalStateException("Pipe read timed out for dump $serviceName")
        }

        return when (val res = readResultRef.get()) {
            is PipeReadResult.Success -> 0 to res.text
            PipeReadResult.Truncated -> throw IllegalStateException("Dump output truncated for $serviceName")
            is PipeReadResult.IoError -> throw IllegalStateException("Dump pipe I/O failed for $serviceName", res.cause)
            null -> throw IllegalStateException("Dump pipe produced no result for $serviceName")
        }
    }

    private fun runShellCommand(serviceName: String, args: Array<String>): Pair<Int, String> {
        val rawBinder = SystemServiceHelper.getSystemService(serviceName)
            ?: throw IllegalStateException("System service not found: $serviceName")
        val wrapped = ShizukuBinderWrapper(rawBinder)

        val outPipe = ParcelFileDescriptor.createPipe()
        val readEnd = outPipe[0]
        val writeEnd = outPipe[1]
        val devNull = ParcelFileDescriptor.open(
            File("/dev/null"),
            ParcelFileDescriptor.MODE_READ_ONLY
        )

        val readResultRef = AtomicReference<PipeReadResult?>()
        val reader = startPipeReader(readEnd, readResultRef)

        val exitCode = AtomicInteger(Int.MIN_VALUE)
        val resultLatch = CountDownLatch(1)
        val receiver = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                exitCode.set(resultCode)
                resultLatch.countDown()
            }
        }

        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeFileDescriptor(devNull.fileDescriptor)
            data.writeFileDescriptor(writeEnd.fileDescriptor)
            data.writeFileDescriptor(writeEnd.fileDescriptor)
            data.writeStringArray(args)
            data.writeStrongBinder(null) // IShellCallback
            receiver.writeToParcel(data, 0)

            val ok = wrapped.transact(SHELL_COMMAND_TRANSACTION, data, reply, 0)
            if (!ok) {
                throw IllegalStateException("SHELL_COMMAND_TRANSACTION failed for $serviceName")
            }
            reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
            runCatching { writeEnd.close() }
            runCatching { devNull.close() }
        }

        runCatching { reader.join(IO_JOIN_TIMEOUT_MS) }
        runCatching { readEnd.close() }
        if (reader.isAlive) {
            throw IllegalStateException("Pipe read timed out for shell cmd $serviceName")
        }

        val received = runCatching {
            resultLatch.await(RESULT_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)

        if (!received || exitCode.get() == Int.MIN_VALUE) {
            throw IllegalStateException("Shell command result not received for $serviceName")
        }

        return when (val res = readResultRef.get()) {
            is PipeReadResult.Success -> exitCode.get() to res.text
            PipeReadResult.Truncated -> throw IllegalStateException("Shell output truncated for $serviceName")
            is PipeReadResult.IoError -> throw IllegalStateException("Shell pipe I/O failed for $serviceName", res.cause)
            null -> throw IllegalStateException("Shell pipe produced no result for $serviceName")
        }
    }

    private fun startPipeReader(
        readEnd: ParcelFileDescriptor,
        resultRef: AtomicReference<PipeReadResult?>
    ): Thread = Thread {
        val result = readBoundedStream(ParcelFileDescriptor.AutoCloseInputStream(readEnd))
        resultRef.set(result)
    }.apply {
        isDaemon = true
        start()
    }
}
