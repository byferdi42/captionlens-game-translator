# CaptionLens Game Translator

A single-device game subtitle translator for Android TV. It reads the English subtitles of the game you are playing on your Xbox and draws the Turkish translation over the game picture on the TV. No phone, camera or capture card is needed; everything runs on the TV itself.

![Turkish subtitle drawn over the game picture](docs/example-subtitle.jpg)

![Turkish translation of an objective line](docs/example-objective.jpg)

*Illustrative images: TVs do not allow screenshots of the HDMI picture, so the caption box the app draws was added to game frames with the same size and position. The first translation is the real result from the GTA 6 pack, the second from live translation.*

It is currently set up for **GTA 6** only and has been tested on a single TV model (see below).

This project uses Xbox connection code copied from [Nino Game Translator](https://github.com/yunusdemirbag/nino-game-translator) and Nino's GTA 6 Turkish translation pack. Without Nino this app would not exist; what was taken from it is listed [below](#what-comes-from-nino-game-translator).

PlayStation support is planned; for now it is Xbox only.

## How it works

TVs do not give apps access to the HDMI picture, so the text on screen cannot be read directly. CaptionLens does this instead:

1. It joins the Xbox's own remote play stream as a second viewer. This stream is never shown; it is only used to read text.
2. It takes two or three frames per second from the stream and reads the text in the subtitle area on the device (Google ML Kit).
3. It looks the sentence up in the ready-made GTA 6 Turkish pack. If the pack does not have it, it asks Google Translate and stores the result on the TV, so the same sentence never goes to the network twice.
4. You play on the TV's own HDMI screen at normal picture quality. The Turkish subtitle is drawn on top of that screen.

An optional setting ("whole-screen translation") also translates phone messages, map and menu text in place while the screen is still. It is off by default and only shows translations from the pack.

## Requirements

- An Android TV (Android 8 or later) on the same network as the Xbox
- An Xbox Series or Xbox One connected to one of the TV's HDMI inputs, with **remote features enabled**
- The Microsoft account that is signed in on the Xbox
- A computer with adb access, for installation

The current build is 32-bit only (armeabi-v7a).

## Tested TV

I tested the app on my own TV by playing GTA 6 for a long time and it works without problems. **I cannot guarantee that it works on any other TV**; it has only been tried on this device.

| | |
|---|---|
| Brand | TCL |
| Model | Smart TV Pro (G10_4K_GB), 55 inch 4K, 2024 |
| Operating system | Android TV, Android 12, 32-bit |
| Processor | Realtek RTD2875P, 4 Cortex-A55 cores, 1.07 GHz |
| Memory | 1.8 GB |
| Console | Xbox, on HDMI 1 |

Resource use measured on this TV during play:

| | |
|---|---|
| Memory | about 100 MB |
| CPU (the app) | about 0.3–0.4 of one core |
| CPU (the system video decoder, on the app's behalf) | about 0.3–0.6 of one core |
| Time to read one subtitle | 0.1–0.25 seconds |
| APK size | 19 MB |

So in total less than one of the four cores is used. The numbers depend on the scene and approach the upper end in fast-moving scenes.

Things that may differ on another TV:

- On this TV the hardware video decoder cannot be used while the HDMI picture is on screen, so the app always uses the software decoder. A stronger device may not need this; a weaker one may not keep up.
- Granting the "display over other apps" permission through adb, and opening the TV's own HDMI screen from inside an app, can vary by manufacturer.
- The current build does not install on 64-bit-only devices.

If you try it on another model, open an issue with the result and I will add it here.

## Installation

Building needs JDK 17 and the Android SDK. A newer JDK fails; if several are installed, point `JAVA_HOME` at JDK 17.

```sh
./gradlew :app:assembleDebug
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell appops set com.captionlens.tv SYSTEM_ALERT_WINDOW allow
```

The last command grants the "display over other apps" permission. The subtitle is drawn over the TV's HDMI screen, so this permission is required, and most Android TVs do not offer it in their settings.

On first launch the app asks for these in order:

1. **Microsoft sign-in:** a code appears on screen. Open `microsoft.com/link` on a phone or computer and enter the code with the account used on the Xbox.
2. **Xbox:** chosen automatically if the account has only one.
3. **Pack:** the GTA 6 Turkish pack is downloaded (about 122 thousand lines).
4. **HDMI input:** pick the input the Xbox is connected to.

Then press **Başlat** (Start); the TV switches to the HDMI screen and subtitles start to appear. The **Back** button on the remote opens the app's menu (return to game, stop, settings). The app's own interface is in Turkish.

## Game settings

For reading to work well, set these in GTA 6's subtitle settings:

- **Subtitle background: solid.** The app treats text inside the dark box as a subtitle. A transparent background causes misses in daytime scenes.
- **Subtitle size: large.** In fast-moving scenes the Xbox lowers the stream resolution and small text becomes unreadable.

## Known limits

- Sentences that are not in the pack are machine-translated; slang and swearing come out worse than the pack's translations. These sentences appear about one second late.
- Live translation uses Google Translate's **unofficial, keyless** endpoint. Google can shut it down or limit it at any time.
- The subtitle text that was read is sent to Google for translation. Nothing else is sent; the Microsoft sign-in is stored only on the TV.
- The Xbox connection does not use an official Microsoft API (the same method as Nino). A change on Microsoft's side can break the app.
- While a remote play session is open, some actions such as holding the Xbox button can end the session; the app then reconnects.
- In dark scenes, text that happens to be in the middle of the screen, such as a sign, can be mistaken for a subtitle.
- English to Turkish only, GTA 6 only.

## Roadmap

- **PlayStation support.** Only Xbox works today. PlayStation's remote play stream uses a different method and needs its own connection layer; no code has been written for it yet.
- Pack selection for games other than GTA 6.
- A 64-bit build and tests on other TV models.

## What comes from Nino Game Translator

CaptionLens was not written from scratch; a significant part of it is copied from [Nino Game Translator](https://github.com/yunusdemirbag/nino-game-translator) (Copyright © 2026 Yunus Demirbağ and Nino contributors, AGPL-3.0). Nino is a much more complete project that does the same job with phone and TV apps; CaptionLens is a small derivative of it that runs on one device with little memory.

From Nino:

- **Xbox connection:** Microsoft sign-in, console list, remote play session and stream (the `xbox` folder under `app/src/nino/`). Some of it is modified for CaptionLens; the changes are marked with `captionlens:` in the files.
- **Pack key and subtitle line helpers** (`PackKey`, `LineText`) and the HTTP/JSON helpers, unchanged.
- **Lookup order:** the order in which a sentence is looked up in the pack follows Nino's logic (`Lookup.kt`).
- **GTA 6 Turkish translation pack:** the app downloads the pack from Nino's shared pool. The translations are that community's work; this repository contains no translation data.

Specific to CaptionLens: drawing over the TV's own HDMI screen, the background service, keyframe-only decoding for low CPU load, the subtitle box and position filters, live translation and the local cache.

## Thanks

Thanks to [Yunus Demirbağ](https://github.com/yunusdemirbag) and everyone who contributes to [Nino Game Translator](https://github.com/yunusdemirbag/nino-game-translator): for working out the Xbox connection, for publishing it as open source, and for the shared translation pool that makes the Turkish subtitles possible. If you want the full experience on phone and TV, with more games and languages, use Nino.

## License

Because of the code taken from Nino, CaptionLens is also licensed under the **GNU Affero General Public License v3.0** (version 3 only). See `LICENSE` and `NOTICE`. Anyone who distributes a modified copy must publish the complete source code under the same license.

This project is not affiliated with Rockstar Games, Microsoft, Sony or Google.
