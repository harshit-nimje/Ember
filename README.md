# Ember

Touch two phones. A file moves. No device list, no accept dialog, no internet.

Kotlin + Jetpack Compose, in the visual language of Still: black paper, Fraunces, one glow, no buttons you don't need.

## How it works
- **The orb is the mode.** It opens in the middle, doing nothing. Drag it **up** and it settles high: you are
  sending. Pull it **down** and it settles low: you are receiving. Its height is the only mode indicator there is.
- **Send:** in send mode, tap the glow to choose one or more files (or Share → Ember from any app, including
  text and links). They list under the orb. Swipe a row left to take it off the batch.
- **Then either** touch the other phone, **or** tap the coloured orb of a phone you can see. Every phone picks
  a colour the first time Ember runs and shows up in your ring as that colour.
- **No NFC? Use a code.** The receiving phone shows six characters in the corner of the page; the sender types
  them and then taps that phone's orb. The code is what proves which phone it is, so the link is as strong as a
  tap instead of as weak as the ring.
- **Receive:** in receive mode, touch a phone that has files queued. They land in `Downloads/Ember`.
- **Speed is heat.** The faster bytes move, the warmer the page glows and the heavier the numerals get.
- **While bytes move**, the orb stops being an orb: it becomes a bead on a line, and the line is the batch.
- **Leaving the app does not stop it.** A transfer runs in a foreground service, so the screen can go off or
  another app can come forward. The notification carries the same progress, and on Android 16 it is a live
  update in the status bar.
- **Nothing ends on its own.** A queued batch stays queued and the app keeps listening for as long as you are
  in send mode. Pulling the orb down is the only way to cancel, and it works mid-transfer too. Cancelling also
  empties the queue, so the next send starts clean; from receive, pushing the orb up is the same cancel.
  Mid-transfer it has to be a real pull to the other side: a brush, a wobble or a drag that ends where it started
  is ignored, so a stray touch cannot throw away a transfer and its queue.
- **Share many.** Share → Ember works for one file or a whole selection from Gallery or Files. A file already on
  the list is not added twice.
- **While bytes move** the small line reads speed and time left; when it ends, the result shows the average
  speed it really managed. A received batch opens Downloads; a single file opens in its own app.
- **While nothing is chosen**, the page talks to itself: one line at a time, teaching the gesture once and then
  saying whatever it likes.
- **When an attempt fails**, the orb sinks and drains of colour for a moment and the queue is still there. Only
  a dead end (no Google Play services, Bluetooth off) stops everything and offers "again" or "leave it".

## The tap
NFC carries only 23 bytes: a version, a public id and a one-time secret (`Pure.kt`, `Handshake`). The file moves over Nearby Connections (BLE to find each other, then Wi-Fi Direct / hotspot for speed).

A batch is one sender and one receiver at a time: both phones in send mode will not connect, because neither
advertises or answers the tap.

There are three ways to link, and they do not all carry the same promise.

- **The tap** proves both sides took part, as described below. Strongest, and the only one that needs nothing
  typed.
- **The ring** is a link to a phone you picked off the screen. There is no shared secret behind it, so it proves
  nothing beyond "you chose that orb while it was advertising". It is the fastest road, and the weakest.
- **The code** is the ring, proven. Six characters from a 32-letter alphabet (no 0/O, no 1/I) are read off the
  receiving phone and typed into the sending one. Both sides turn the code into the same 32 bytes
  (`Code.secret`) and prove the link with them exactly as a tap does, so a phone that is not the one showing
  that code cannot take the batch. It is the only road on a phone with no NFC, and it is tucked in the corner
  because it should never be the thing you notice.

The code and the tap share one secret per arming: the receiving phone invents the code, derives the tap's
handshake from it, and offers both at once. Either one proves the same link.

Nearby encrypts the link but cannot know *which* phone you meant. So after connecting, each side proves it took part in the tap: an HMAC-SHA256 keyed by the NFC secret over the link's own authentication token (`Wire`). A stranger who sees the public id on the air cannot produce it, and a proof cannot be replayed on another link. The sender sends nothing until the receiver's proof checks out. The receiver also refuses any connection that arrives more than 20 s after a touch.

## The radio
Nearby Connections picks the transport. Ember asks for the fast one: `ConnectionType.DISRUPTIVE` (Wi-Fi Direct,
which moves the bytes, at the cost of possibly dropping the phone's other Wi-Fi links while it runs) plus
`setDisruptiveUpgrade(true)`, so a link that started slow can be upgraded mid-transfer instead of living with the
first choice (`Courier.kt`, `options`).

This is a request, not a guarantee: Nearby still settles for what the two radios and the OS allow. The default,
`ConnectionType.BALANCED`, is more polite and often slower. If a transfer on your phones feels slow, that flag is
the first thing to try turning off, and two phones with a stopwatch are the only real measurement.

## What v1 is not
- **Offline path only.** The server-brokered online path (walk away after the tap) is not built yet.
- **One network call, for updates.** Once per launch Ember asks the repo whether a newer release exists and
  offers it in the corner, with a "later" that is remembered. Nothing about a transfer ever leaves the phones.
- **Needs Google Play services** (Nearby Connections).
- **Android only.** iOS cannot take part in the tap, and has no ring to appear in.
- **One peer at a time, app open on both phones.** Receiving does not work from the background.
- **NFC phone-to-phone varies by maker.** Test on more than one pair. Without NFC the ring still works.
- **No QR.** The pairing code is typed, not scanned; a QR would need a camera path (CameraX plus a decoder)
  and buys little over six characters read off a screen.
- **Compiles and its unit tests pass in CI, but it has not been run on a device.** The handshake, framing,
  proofs, slots, batch offsets, ETA, version tags, the pairing code and the orb's release rules are covered
  (66 tests); the radio behaviour is
  not, and that is where the surprises live.

## Signing

Release builds are signed with a real key when CI has one, and with the debug key otherwise (so a fork, a PR
or a laptop with no secrets still builds something installable). To give the repo its own permanent key:

```bash
keytool -genkeypair -v -keystore ember-release.jks -alias ember \
  -keyalg RSA -keysize 4096 -validity 10000 -storepass 'YOUR-PASSWORD' -dname "CN=Ember, O=Ember, C=IN"
```

Then base64 it and add four repository secrets (`Settings → Secrets and variables → Actions`):

| Secret | Value |
| --- | --- |
| `KEYSTORE_BASE64` | the `.jks`, base64-encoded |
| `KEYSTORE_PASSWORD` | the `-storepass` you chose |
| `KEY_ALIAS` | `ember` |
| `KEY_PASSWORD` | the same as the store password (PKCS12 uses one password) |

Keep `ember-release.jks` somewhere safe and out of the repo: losing it means future builds can no longer
install over existing ones, and the app has to be uninstalled first.

## Build
```bash
gradle :app:testDebugUnitTest :app:assembleDebug     # Gradle 8.9, JDK 17
```

`compileSdk = 36` (Android 16) for `Notification.ProgressStyle`; `targetSdk` stays 35.
The GitHub workflow runs the tests, builds the APK and attaches it to a release on every push to `main`.

## Files
- `Pure.kt` handshake, the pairing code, NFC framing, proofs, batch slots, speed and heat maths (plain JVM,
  tested)
- `Courier.kt` Nearby transport, the proof exchange, the ring of peers
- `TransferService.kt` the foreground service and the live notification
- `Update.kt` asks the repo whether a newer release exists (the only network call)
- `TapService.kt` receiving half of the tap (host card emulation)
- `TapViewModel.kt` the state machine behind every screen
- `ui/Root.kt` every screen; `ui/Theme.kt` and `Feel.kt` carried over from Still
