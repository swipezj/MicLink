# MicLink protocol v1

The receiver accepts one phone on a private IPv4 address, TCP port 48732. Loopback is permitted only for diagnostic mode on the receiver. The Android QR parser accepts only private LAN addresses. The integration test substitutes loopback after parsing.

| Step | Direction | Wire data |
| --- | --- | --- |
| Pairing | PC screen to phone | QR text `ML1:<IPv4>:<SHA256>:<ticket>`. SHA256 is the 64-character uppercase hex digest of the DER leaf certificate. The ticket is 16 random bytes encoded as 32 uppercase hex characters. |
| TLS | Both | TLS 1.3. The phone pins the scanned certificate digest and checks the certificate's validity period before sending its ticket. |
| Authentication | Phone to PC | Four ASCII bytes `ML01`, then the 16 raw ticket bytes. |
| Acceptance | PC to phone | Two ASCII bytes `OK`. The receiver stops accepting connections. |
| Audio | Phone to PC | Continuous headerless PCM. Each frame has 480 signed 16-bit little-endian samples, one channel, 48 kHz. |
| Heartbeat | PC to phone | One ASCII period after every 25 complete frames, nominally every 250 ms. |

The ticket expires after 120 seconds or one successful connection. A new receiver process generates a new certificate and ticket. Anyone who can see the QR can attempt to pair first. Keep QR codes out of screenshots, recordings, issue reports and CI logs. A stalled client can delay another pairing attempt. The design assumes a trusted LAN.

## Timing

A frame is 960 bytes or 10 ms. The payload rate is 768 kbit/s. A stream read may return only part of a frame. The receiver accumulates a complete frame before decoding it. Mute uses the same cadence and format with all-zero samples. A four-second socket read timeout helps detect loss of the peer. Neither side automatically reconnects.

On Windows the queue starts playback after 30 ms of samples. If a new frame would push the queue above 80 ms, the receiver discards older samples and retains the most recent 30 ms. An empty queue causes silence and another prefill. Those numbers describe the local queue only. TCP stalls, OS buffers, the virtual cable and the receiving application all affect end-to-end delay.

## Code map

- [Ticket and TLS client](../android/app/src/main/java/dev/miclink/Link.kt)
- [Mute and frame conversion](../android/app/src/main/java/dev/miclink/AudioLoop.kt)
- [Android session lifecycle](../android/app/src/main/java/dev/miclink/MicService.kt)
- [Receiver and framing](../receiver/src/main.rs)
- [Windows output and queue](../receiver/src/audio.rs)
