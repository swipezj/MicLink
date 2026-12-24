# Contributing to MicLink

English and Russian reports are welcome. For a first change, try improving a setup step, adding a QR parser test or checking background audio on another Android model.

## Reproduce a problem

Include Android and Windows versions, the app and receiver versions, and whether the problem occurs with `--meter` or with VB-CABLE. Note how long the session ran before the problem. Copy only the relevant counter values. Never share a pairing QR, its text, raw microphone data or a full terminal screenshot.

## Run the tests

Use the [build prerequisites](README.md#build-from-source). No phone, driver, signing key or internet-facing listener is required for the tests. The first build downloads dependencies.

From the project root on Windows in PowerShell, run

```powershell
cd receiver
cargo fmt --check
cargo test --locked
cargo build --locked
$env:MICLINK_RECEIVER = (Resolve-Path .\target\debug\miclink.exe).Path
cd ..\android
.\gradlew.bat :app:testDebugUnitTest --rerun-tasks
cd ..
```

On Linux the diagnostic receiver supports all loopback tests. Set `ANDROID_HOME` and use JDK 17. If your ZIP extractor drops executable permissions, run `chmod +x android/gradlew` first.

```bash
(cd receiver && cargo fmt --check && cargo test --locked && cargo build --locked)
export MICLINK_RECEIVER="$PWD/receiver/target/debug/miclink"
(cd android && ./gradlew :app:testDebugUnitTest --rerun-tasks)
python3 scripts/check_tests.py
```

Without `MICLINK_RECEIVER`, the Kotlin suite skips `receiverInterop`. The CI check rejects skipped tests. The test starts the Rust receiver in loopback meter mode, decodes its terminal QR, checks that the wrong fingerprint and ticket fail, and exercises five seconds of mute followed by a resume on the same connection. It uses TCP 48732 on localhost and an artificial input. Physical microphone capture, lock-screen controls and Windows audio playback need a separate device check.

## Before opening a pull request

- Keep changes focused. Describe the behavior you expect and how you checked it.
- For audio changes, try ten minutes with the screen locked, mute and resume twice, and stop from the notification. Record whether the receiver's gap and buffer reset counts changed.
- For protocol changes, update [the wire format](docs/protocol.md) and its integration test together.
- Keep generated apps, private keys, paired device data and driver packages out of commits.
- Keep third-party notices up to date if you change dependencies.

## Next milestone

The first Windows driver experiment should expose a single capture endpoint, accept 48 kHz mono PCM from the receiver and deliver silence after the sender disconnects. Test installation, capture and removal on a disposable Windows system. Keep the existing VB-CABLE path available. Driver signing, installation and publication are separate from regular application builds.
