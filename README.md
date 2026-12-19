# GuessWhat（不告诉你）

[简体中文](README_ZH.md) | English

> One-tap Quick Settings kill-switches for your camera and microphone — no root, no app icon, no background running.

## What it does

Many Android phones hide the system camera and microphone kill-switches deep inside Settings, or only disable them for the main user while leaving cloned apps and work profiles open.

**GuessWhat** puts two clean switches (**Camera** and **Microphone**) right in your Quick Settings shade:

- **One-tap global block**: blocks the camera or microphone across **all users** on the phone (including work profiles and cloned/dual apps)
- **Zero bloat**: no launcher icon, no pages, no settings, no ads, no background service (~200 KB)
- **Lock-screen safe**: tapping while locked only refreshes the status — nobody can flip your switches without unlocking
- **No root required**: powered by [Shizuku](https://shizuku.rikka.app/) (works on Android 12+)

## How to use

1. Install and start [Shizuku](https://shizuku.rikka.app/)
2. Install **GuessWhat** *(there is no home-screen icon — this is intentional)*
3. Pull down Quick Settings → tap **Edit** → drag **Camera** and **Microphone** into your panel
4. Tap a tile to grant Shizuku permission, then tap again to toggle

## Tile states

The icon shows whether it is Camera or Microphone; the label shows only three states:

- **Enabled** — camera / mic can currently be used; tap to disable everywhere
- **Disabled** — camera / mic is blocked; tap to re-enable everywhere
- **Unauthorized** — Shizuku is not running or not granted yet; tap to authorize

## Good to know

- **Uninstalling or stopping Shizuku will NOT automatically re-enable** a disabled camera/mic. You can always re-enable it anytime in **Settings → Privacy → Camera / Microphone access**, or tap "Unblock" when opening the Camera app.
- **Honest limit**: this stops third-party apps from secretly filming or recording you. No app can stop a phone's own operating system or hardware driver from bypassing software switches — for that, use a physical camera cover or GrapheneOS.

## Tested devices

- OPPO PGX110 (ColorOS 15 / Android 15, including cloned apps)
- HONOR SDY-AN00 (MagicOS 7.0 / Android 12)

## Related projects (The Trilogy)

- **GuessWhat（不告诉你）** — This repository
- **[DoNotComplain（不许抱怨）](https://github.com/Huai-Tian/DoNotComplain)** — Silences in-app "please enable notifications" nags when you turned notifications off
- **[NotYourJob（不归你管）](https://github.com/Huai-Tian/NotYourJob)** — Break free from system restrictions on app permissions

## ⚖️ Disclaimer

- **Purpose Limitation**:
  This project is intended for **personal device privacy management, Android system research, and educational purposes** only. Do not use this project for any illegal purpose.

- **Usage Risk Warning**:
  Disabling camera or microphone access globally across all users may affect calls, voice assistants, camera apps, or work-profile workflows until you re-enable them. You should assess the impact before use. The developer and contributors **are not responsible for any missed communications, workflow disruptions, or other losses** arising from use of this software.

- **No Warranty**:
  This software is provided under the terms of its license (GPL-3.0), **without any express or implied warranties**, including but not limited to the warranties of merchantability, fitness for a particular purpose, and non-infringement.

- **Compatibility Disclaimer**:
  This software **does not guarantee full compatibility with all Android versions, OEM ROMs, or Shizuku setups**. The developer assumes no responsibility for functional issues or losses caused by system updates, ROM modifications, or other uncontrollable factors.

- **Limitation of Liability**:
  To the fullest extent permitted by applicable law, **in no event shall the author or contributors be liable** for any direct, indirect, incidental, special, or consequential damages arising out of or in connection with the use or inability to use this software, even if advised of the possibility of such damages.

- **User Responsibility**:
  Users assume all legal responsibilities arising from the use of this project.

- **Final Interpretation**:
  The final interpretation of this disclaimer belongs to the author of this project.

## 🚫 Non-Commercial Statement

This project was started by the developer out of personal interest and is **non-commercial** in nature:

- **Permanently free**: no paid features, memberships, subscriptions, or in-app purchases
- **No sponsorship channels**: the author has never opened sponsorship channels and accepts no donations of any kind
- **Research & personal-use oriented**: positioned as a personal privacy utility and Android framework research project, not a commercial product

**License is GPL-3.0 only — no commercial exceptions.** This project is offered under the terms of the GPL-3.0 (see [LICENSE](LICENSE)), and **every use must comply with that license in full**. What GPL requires — source availability and the same license for derivatives — is exactly what it means to use this project. **Commercial use that cannot accept GPL terms does not have the author's authorization**: the author does not offer, and will not negotiate, dual licensing, commercial exceptions, or proprietary redistribution. Reselling builds for profit while ignoring GPL obligations is copyright infringement.

- **Attribution and statement integrity**:
  Redistribution of unmodified builds is permitted only together with this statement and proper attribution. **Removing, altering, or obscuring this non-commercial statement when redistributing is prohibited.**
- **Official channels only**:
  Obtain this app **only** from this repository (GitHub) or its official Releases. Builds from any other source are unofficial, unverified, and used entirely at the downloader's own risk. The developer assumes no responsibility for any issues arising from unofficial sources, and **reserves the right to pursue legal remedies against violations of the above terms**.

## 💬 Feedback

Issues and compatibility reports are welcome via GitHub Issues.

## ⭐ Support the Project

If this tiny switch saved you some peace of mind, consider giving it a ⭐ on GitHub.
