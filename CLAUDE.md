# CaptionLens Game Translator

Single-device Android TV app (`com.captionlens.tv`) that reads English game subtitles from an Xbox and draws the Turkish translation over the TV's own HDMI picture. Currently GTA 6 only. The user writes in Turkish; reply in Turkish. UI strings, log messages and code comments are Turkish.

## Priorities (set by the user)

1. **Low memory use** is the stated design goal (currently ~100 MB PSS).
2. **TV temperature is critical**: keep CPU load low. Measure CPU with `top` before and after any change to decoding or OCR, and report the cost. Thermal sensors are not readable over adb, so CPU load is the proxy.
3. The main purpose is translating **subtitles only**. Whole-screen translation exists as a setting and must stay **off by default**.

## How it works

- HDMI video cannot be captured by apps on this TV (sideband + secure layer; `screencap` is empty while HDMI is shown). So the app joins the Xbox's own remote-play stream (WebRTC) only to read text. The user plays on the TV's native HDMI screen.
- `PlayService` (foreground service) owns the stream, the reader and the overlay windows (caption, HUD, whole-screen view). Overlays take no focus or touch.
- `GlassActivity` is a fully transparent activity kept above the TV's HDMI screen. Its only job is to make the app the top app: when the app is not top-app, Android gives it 3 of 4 cores and OCR goes from ~0.1 s to ~1 s. Do not remove it without re-measuring OCR time.
- `MainActivity` is the setup chain and menu: Microsoft device-code sign-in → console → pack download → HDMI input → menu.
- `Reader` crops the subtitle band, skips OCR when the band's bright-pixel signature is unchanged, runs ML Kit, then filters lines: horizontally centred, and inside a dark box when the surroundings are bright enough to tell.
- Lookup order: Nino pack (`Pack`, mmap'd, zero heap) → local cache → keyless Google Translate (`Translator`, cached in `files/canli-ceviri.tsv`). Whole-screen items use the pack only.
- Repeated noisy readings of one subtitle are treated as the same subtitle (`Reader.similar`, character bigrams) so the caption does not flicker or re-request.

## Stream decoding (`app/src/nino/.../XboxStreamSource.kt`)

- **Software decoder only.** While the TV shows HDMI, the Realtek hardware decoder fails with `ERROR(0x80001000)`, also at 720p.
- **Keyframe-only decoding:** delta frames are dropped undecoded. Keyframes are requested directly on the control channel (`videoKeyframeRequested`); returning `VideoCodecStatus.ERROR` is only the fallback because it makes libwebrtc reopen the decoder. Dropped frames return `OK` (any other status triggers immediate keyframe requests) and are still acked to the Xbox.
- The keyframe itself is the blurriest frame; the frame handed to OCR is the 4th output after it (`FEED_AFTER_KEY = 5`, `DELIVER_AT = 4`).
- 720p profile, 6 Mbps cap. 4 Mbps made subtitles unreadable in motion; 12 Mbps overloaded the decoder. In motion the Xbox may still drop to 540p; the reader then upscales the band 2x.
- Audio is not used.

## Code layout

- `app/src/main/kotlin/com/captionlens/tv/`: this project's own code.
- `app/src/nino/kotlin/com/ninotranslator/`: code copied from Nino Game Translator (AGPL-3.0). Keep the licence headers. `XboxStreamSource.kt`, `XboxAccount.kt`, `XboxStreamApi.kt` are modified (marked `captionlens:` in comments); `Shims.kt`, `FrameSource.kt`, `CrashLog.kt` are small stand-ins for Nino classes. The pack key (`PackKey`) must stay byte-identical to Nino's or pack lookups stop matching.
- The project is AGPL-3.0-only because of this code. Keep `LICENSE` and `NOTICE`.

## Build and run

- JDK 17 is required; the system default `java` on the user's machine is 17 (`/usr/lib/jvm/java-17-openjdk-amd64`). Android Studio's bundled JBR 25 is too new for AGP 8.7. No machine-specific path is kept in `gradle.properties` because the repo is public.
- `./gradlew :app:assembleDebug`, then `adb -s 192.168.1.111:5555 install -r app/build/outputs/apk/debug/app-debug.apk`.
- The APK is armeabi-v7a only; the target TV is 32-bit.
- Overlay permission: `adb shell appops set com.captionlens.tv SYSTEM_ALERT_WINDOW allow`.

## Target TV

TCL "Smart TV Pro" (G10_4K_GB, 55" 4K, 2024) at `192.168.1.111:5555`: Android 12, 32-bit, Realtek RTD2875P (4x Cortex-A55 at 1.07 GHz), 1.8 GB RAM. Xbox on HDMI 1.

- `adb shell input tap/swipe` does not reach apps. Drive UIs with D-pad keyevents and read the screen with `uiautomator dump`.
- The logcat buffer is only 64 KB, so past events are usually gone. Record live (`logcat -T 1 CaptionLens:V NinoXbox:I '*:S'`) or use the journal below.
- The Xbox sends HDMI-CEC "Active Source" (e.g. when the Xbox button is held), which makes TCL's `com.tcl.tv/.TVActivity` come to the front. The service keeps running; only the glass activity is displaced, so OCR is slow until the user picks "Oyuna dön".

## Diagnostics

- Log tag `CaptionLens`; the service logs one summary line every 10 s (keyframes, frames, OCR count and time, hits, live translations, misses).
- Journal of every newly read line: `/sdcard/Android/data/com.captionlens.tv/files/okunan.txt`. Marks: `+` pack hit, `~` cached live translation, `?` sent to live translation, `-` not translatable.
- Creating a file named `dump` in that folder makes the reader save the band it sees as `serit-N.pgm` every 1.5 s (last 40). Remove the file afterwards.
- Screenshot test: push images to a folder under the app's external files dir and run `adb shell am start -n com.captionlens.tv/.MainActivity --es test <dir>`; results go to `<dir>/sonuc.txt` (band result and whole-screen result per image). Force-stop the app first so the live service does not skew timings. Nino's `testdata/gta6` images were used for this.
- The HDMI picture cannot be seen from adb. Anything about how the result looks on screen has to be confirmed by the user.

## Game settings the reader depends on

In GTA 6: subtitle background **solid** (transparent background was skipped in daytime scenes) and a large subtitle size.

## External dependencies to be careful with

- The pack is downloaded from Nino's server (`PACK_URL` in `MainActivity`). It is their data and their hosting.
- Live translation uses an unofficial, keyless Google Translate endpoint; it can stop working at any time.
- The Xbox connection is not an official Microsoft API.
