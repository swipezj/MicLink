# MicLink

[Русская версия](docs/README.ru.md) · [Contributing](CONTRIBUTING.md) · [Protocol](docs/protocol.md) · [MIT](LICENSE)

Use an Android phone as a microphone for Discord, OBS or another Windows app on your local network. Pair by scanning a one-time QR code. No account or relay server is needed.

**Preview** · Android 0.2.0 (Kotlin) · Windows receiver 0.1.0 (Rust). The phone UI is in Russian. The receiver currently uses [VB-CABLE](https://vb-audio.com/Cable/) to make audio available as a recording device. The driver is installed separately.

## Build from source

You need Windows 10/11 x64, Rust 1.90 or later with the MSVC toolchain and C++ build tools, JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` to your SDK directory or open `android/` in Android Studio. Use an Android 10+ phone with a camera and microphone.

From the repository root in PowerShell, build the receiver and the development APK.

```powershell
cargo build --manifest-path receiver/Cargo.toml --release --locked
cd android
.\gradlew.bat :app:assembleDebug
cd ..
```

Install `android/app/build/outputs/apk/debug/app-debug.apk` on your phone. The development app appears as **MicLink Dev** and can coexist with the preview. Use only one at a time.

## First connection

1. Connect the phone and PC to the same trusted LAN. Run `.\receiver\target\release\miclink.exe --meter` in a dark terminal. Allow incoming TCP 48732 on the private network if prompted.
2. Select **Сканировать QR-код** on the phone. Scan only your own screen. The QR contains a secret and expires after two minutes. Check the IP address and tap **Включить микрофон**. Grant microphone and notification permissions, then tap again if prompted.
3. Speak. The receiver's `Frames` count should increase and `peak` should respond. Meter mode does not play audio. Tap **Стоп** to end the session.
4. For app audio, install VB-CABLE, set **CABLE Input** to 48 kHz, and run `.\receiver\target\release\miclink.exe` without `--meter`. Pair again. Select **CABLE Output** as the microphone in Discord or OBS. Keep your normal speakers as the Windows playback default.

**Locking the phone keeps the microphone active.** Mute releases the microphone and transmits silence over the existing connection. Unlock to resume. Stop ends the session and invalidates the pairing. Other apps with access to the virtual device can record its audio.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| QR appears inverted or wraps | Use `--light` in a light terminal or reduce the terminal font size. |
| PC shows a VPN address | Use `--bind 192.168.1.15` with the PC's actual private IPv4 address. |
| No connection | Check the QR timeout, private firewall profile and client isolation on guest Wi-Fi. |
| Level moves but Discord is silent | Check the selected recording endpoint and restart without `--meter`. |
| Stream stops with screen off | Check background activity limits for MicLink and note how long it took. |

## Development

The [test guide](CONTRIBUTING.md) includes a hardware-free Kotlin/Rust integration test. The next design goal is a separate Windows capture driver. Keep VB-CABLE usable while the driver is experimental. Network access, pairing and future voice processing belong in the receiver.

MicLink code is released under the [MIT license](LICENSE). Dependencies retain their [own licenses](THIRD_PARTY_NOTICES.txt). No Windows driver or release signing key is included.
