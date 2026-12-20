# Ember

Touch two phones. A file moves. No device list, no accept dialog, no internet.

Kotlin + Jetpack Compose, in the visual language of Still: black paper, Fraunces, one glow, no buttons you don't need.

## How it works
- **Send:** hold the glow, pick a file (or Share → Ember from any app). The file name appears. Touch the other phone.
- **Receive:** just have Ember open. Touch a phone that has a file queued. It lands in `Downloads/Ember`.
- **Speed is heat.** The faster bytes move, the warmer the page glows and the heavier the numerals get.
- Swipe left to set a queued file aside.

## The tap
NFC carries only 23 bytes: a version, a public id and a one-time secret (`Pure.kt`, `Handshake`). The file moves over Nearby Connections (BLE to find each other, then Wi-Fi Direct / hotspot for speed).

Nearby encrypts the link but cannot know *which* phone you meant. So after connecting, each side proves it took part in the tap: an HMAC-SHA256 keyed by the NFC secret over the link's own authentication token (`Wire`). A stranger who sees the public id on the air cannot produce it, and a proof cannot be replayed on another link. The sender sends nothing until the receiver's proof checks out. The receiver also refuses any connection that arrives more than 20 s after a touch.

## What v1 is not
- **Offline path only.** The server-brokered online path (walk away after the tap) is not built yet.
- **Needs Google Play services** (Nearby Connections).
- **Android only.** iOS cannot take part in the tap.
- **One file, one peer, app open on both phones.** Receiving does not work from the background.
- **NFC phone-to-phone varies by maker.** Test on more than one pair.
- **Not compiled or run on a device when this was written.** Only `Pure.kt` was compiled and tested (30 tests). CI will build the rest; expect a small round of compile and on-device fixes.

## Build
```bash
gradle :app:testDebugUnitTest :app:assembleDebug     # Gradle 8.9, JDK 17
```
The GitHub workflow runs the tests, builds the APK and attaches it to a release on every push to `main`.

## Files
- `Pure.kt` handshake, NFC framing, proofs, speed and heat maths (plain JVM, tested)
- `Courier.kt` Nearby transport and the proof exchange
- `TapService.kt` receiving half of the tap (host card emulation)
- `TapViewModel.kt` the state machine behind every screen
- `ui/Root.kt` every screen; `ui/Theme.kt` and `Feel.kt` carried over from Still
