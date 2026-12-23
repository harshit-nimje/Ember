# Ember

Touch two phones. A file moves. No device list, no accept dialog, no internet.

Kotlin + Jetpack Compose, in the visual language of Still: black paper, Fraunces, one glow, no buttons you don't need.

## How it works
- **The orb is the mode.** It opens in the middle, doing nothing. Drag it **up** and it settles high: you are
  sending. Pull it **down** and it settles low: you are receiving. Its height is the only mode indicator there is.
- **Send:** in send mode, tap the glow to choose one or more files (or Share → Ember from any app, including
  text and links). They list under the orb. Swipe a row left to take it off the batch.
- **Then either** touch the other phone, **or** tap the glowing orb of a receiving phone nearby. Each phone rolls
  its orb colour once per boot, so you can match the orb you see to the phone beside you. No NFC needed.
- **Receive:** in receive mode, touch a phone that has files queued. They land in `Downloads/Ember`.
- **Speed is heat.** The faster bytes move, the warmer the page glows and the heavier the numerals get.
- **While bytes move**, the orb stops being an orb: it becomes a bead on a line, and the line is the batch.
- **Leaving the app does not stop it.** A transfer runs in a foreground service, so the screen can go off or
  another app can come forward. The notification carries the same progress, and on Android 16 it is a live
  update in the status bar.
- **Nothing ends on its own.** A queued batch stays queued and the app keeps listening for as long as you are
  in send mode. While linking or transferring, the orb and Back are locked: the ✕ is the only way to cancel,
  and it cancels on both phones. For several receivers, use "send to another" after each one.
- **Share many.** Share → Ember works for one file or a whole selection from Gallery or Files. A file already on
  the list is not added twice.
- **While bytes move** the small line reads speed and time left; when it ends, the result shows the average
  speed it really managed. A received batch opens Downloads; a single file opens in its own app.
- **While nothing is chosen**, the page talks to itself: one line at a time, teaching the gesture once and then
  saying whatever it likes.
- **Updates install from inside the app.** When a newer release exists, the corner offers it; tapping downloads
  the APK and opens the system installer. Android still asks you to confirm, and the first time you will have to
  allow Ember to install apps.
- **When an attempt fails**, the orb sinks and drains of colour for a moment and the queue is still there. Only
  a dead end (no Google Play services, Bluetooth off) stops everything and offers "again" or "leave it".

## The tap
NFC carries only 39 bytes: a version, a public id and a one-time secret (`Pure.kt`, `Handshake`). The file moves over Nearby Connections (BLE to find each other, then Wi-Fi Direct / hotspot for speed).

A batch is one sender and one receiver at a time: both phones in send mode will not connect, because neither
advertises or answers the tap.

There are two ways to link, and they do not carry the same promise.

- **The tap** proves both sides took part, as described below. Strongest, and the only one that needs nothing
  typed.
- **The ring** is a link to a phone you picked off the screen. There is no shared secret behind it, so it proves
  nothing beyond "you chose that orb while it was advertising". It is the fastest road, and the weakest.

A receiving phone accepts anyone nearby who taps its orb, so only put the orb down when you mean to be found.

Nearby encrypts the link but cannot know *which* phone you meant. So after a tap, each side proves it took part:
an HMAC-SHA256 keyed by the NFC secret over the link's own authentication token (`Wire`). A stranger who sees the
public id on the air cannot produce it, and a proof cannot be replayed on another link. The sender sends nothing
until the receiver's proof checks out.

## What v1 is not

- **One peer at a time.** The sender's app must be open. The receiver can turn on the Quick Settings tile
  instead, which keeps a silent notification while it listens. Not yet verified on a device.
- **NFC phone-to-phone varies by maker.** Test on more than one pair. Without NFC the ring still works.
- **It asks for location.** Nearby Connections will not discover nearby phones without the location permission
  and location switched on, on a lot of devices, whatever the Android version. Nothing is ever used to find
  where you are: the permission is the price of the radio, and the app says so when it is missing.
- **Compiles and its unit tests pass in CI, but it has not been run on a device.** The handshake, framing,
  proofs, slots, batch offsets, ETA, version tags, the orb's release rules are covered
  (58 tests); the radio behaviour is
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
- `Pure.kt` handshake, NFC framing, proofs, batch slots, speed and heat maths (plain JVM,
  tested)
- `Courier.kt` Nearby transport, the proof exchange, the ring of peers
- `TransferService.kt` the foreground service and the live notification
- `Update.kt` asks the repo whether a newer release exists (the only network call)
- `TapService.kt` receiving half of the tap (host card emulation)
- `TapViewModel.kt` the state machine behind every screen
- `FanQueue.kt` who is next, done and owed in a group send
- `Listen.kt` the Quick Settings tile's background receiver
- `ui/Root.kt` the stage; `ui/Pages.kt` the pages; `ui/Theme.kt` and `Feel.kt` carried over from Still

## iPhone link (test)

The one road that uses the internet: in send mode, **iPhone link** uploads the queue, then the tap hands the iPhone a
download page. Links die after an hour. 100 MB a file.

The other way: in receive mode, **from iPhone** shows a 6-digit code. The iPhone touches the phone, or types the code
at the worker's address, picks files, and Android asks before saving. Redeploy the worker after updating.

Storage is Workers KV, which needs no card on the free plan. `store.js` gives the worker the same get/put/list/delete
it had with R2: a file up to 20 MB is one value, a bigger one is cut into 20 MB parts under a `blob/` prefix and
streamed back in order, so the 100 MB limit still holds (5 parts). Parts expire two hours after they are written.

```sh
cd web
npx wrangler login
npx wrangler kv namespace create ember-kv   # prints an id, paste it into wrangler.jsonc
npx wrangler deploy                         # prints https://ember-drop.<you>.workers.dev
npx wrangler secret put UPLOAD_KEY          # any long random string
```

Then add repo secrets `EMBER_LINK_BASE` (that URL) and `EMBER_UPLOAD_KEY` (that string) and build. The key ships
inside the APK, so anyone who unpacks a public release can upload to your store. The worker refuses uploads once it
holds 800 MB, which bounds the 1 GB free tier; redeploy it after changes.

Free-plan ceilings worth knowing: 1 GB stored, 1,000 KV writes a day (a 100 MB file is about 6), 100,000 reads a day,
and reads can lag a write by up to a minute across regions, so a phone on the same Wi-Fi may see a file a moment late.
