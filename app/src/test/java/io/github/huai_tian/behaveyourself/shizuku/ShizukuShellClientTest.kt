package io.github.huai_tian.behaveyourself.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

class ShizukuShellClientTest {

    @Test
    fun readBoundedStream_midStreamIoException_returnsIoErrorNeverSuccess() {
        // Codex P2-2: First read returns a valid first UserInfo line, second read throws IOException.
        // Must NOT silently succeed with a partial user list!
        val firstChunk = "Users:\n\tUserInfo{0:Owner:c13} running\n"
            .toByteArray(StandardCharsets.UTF_8)
        val failingStream = object : InputStream() {
            private var callCount = 0

            override fun read(): Int = throw IOException("unused")

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                callCount++
                if (callCount == 1) {
                    val n = minOf(len, firstChunk.size)
                    System.arraycopy(firstChunk, 0, b, off, n)
                    return n
                }
                throw IOException("Simulated broken pipe after first UserInfo")
            }
        }

        val result = ShizukuShellClient.readBoundedStream(failingStream, maxBytes = 4096)
        assertTrue("Mid-stream IOException must return IoError, got $result", result is PipeReadResult.IoError)
    }

    @Test
    fun readBoundedStream_truncationAndNormalSuccess() {
        val okInput = ByteArrayInputStream("hello".toByteArray(StandardCharsets.UTF_8))
        assertEquals(PipeReadResult.Success("hello"), ShizukuShellClient.readBoundedStream(okInput, 16))

        val hugeInput = ByteArrayInputStream("0123456789ABCDEF".toByteArray(StandardCharsets.UTF_8))
        assertEquals(PipeReadResult.Truncated, ShizukuShellClient.readBoundedStream(hugeInput, 8))
    }
}
