# Find My Phone (DIY)

A minimal Android app: text a secret keyword to the phone, and it texts back
a Google Maps link to its current location.

## How it works
1. `SmsReceiver` listens for every incoming SMS.
2. If the message body starts with your secret keyword, it checks what
   follows and runs the matching command:

   | You text                  | It does                                                    |
   |----------------------------|-------------------------------------------------------------|
   | `<keyword>`                 | Gets current location, texts back a Google Maps link       |
   | `<keyword> RING`            | Plays a loud looping alarm sound, even if phone is on silent |
   | `<keyword> RING STOP`       | Stops the sound                                             |

   Replace `<keyword>` with whatever you set in the app (no brackets, no
   space before it — e.g. if your keyword is `Xk9locate47q`, you'd text
   `Xk9locate47q RING`).
3. Location requests use `LocationService` (see below for the offline-GPS
   details). Ring requests use `RingService`, which needs no permissions
   beyond audio playback — it works even with Location and Bluetooth off,
   since it doesn't need either.

## The RING feature
When triggered, three things run together so the phone is easy to find
whether you can hear it, feel it in a pocket, or spot it in a dark room:
- **Sound** — forces the ALARM audio stream to max volume and loops a system
  alert tone using `AudioAttributes.USAGE_ALARM` — the same mechanism the
  built-in alarm clock uses, which is generally able to play even when the
  phone is set to silent or vibrate (Do Not Disturb mode can still suppress
  it, depending on the phone's DND settings).
- **Vibration** — continuous buzz/pause pattern for the duration.
- **Flashlight** — blinks the camera torch on/off every ~400ms. Skipped
  automatically (with no error) on devices with no flash hardware.

None of these three need a dangerous runtime permission — vibration and
flashlight are both permission-free on modern Android, so this doesn't add
any new permission prompts beyond what Location/Ring already needed.

All three stop together, and volume is restored to whatever it was before
ringing started, so nothing is permanently changed.
- If you forget you left it ringing, just text `<keyword> RING STOP` at any
  time to silence everything.

## Setup
1. Open this folder in Android Studio (Hedgehog or newer), let it sync Gradle.
2. Build and install the APK on the phone you want to be able to locate.
3. Open the app:
   - Enter a long, hard-to-guess keyword (don't use "find" or "1234" — anyone
     who learns it can request your location).
   - Tap **Grant SMS & location permissions** and accept all prompts.
   - On Android 10+, you'll get a second prompt for "Allow all the time"
     location — say yes, otherwise the service may fail to get a fix when
     the app isn't open.
   - Tap **Disable battery optimization for this app** so Android doesn't
     kill the receiver in the background.
4. Test it: from another phone, text the exact keyword to this phone. Within
   a few seconds you should get a reply with a maps link.

## How it gets a location fix with mobile data OFF
`LocationService` now goes straight to Android's raw `GPS_PROVIDER`
(satellite-only, no data or Wi-Fi required) instead of relying on Google's
"fused" location, which normally leans on Wi-Fi/cell data for speed. Order:

1. **Raw GPS** — waits up to 90 seconds for a fix. This is deliberately long:
   without a data connection the phone can't download A-GPS assistance data,
   so a cold GPS lock can take much longer than the few seconds you're used
   to with data on. It still works with data fully off, just slower.
2. **Last known GPS fix** (if under 15 min old) — used if step 1 times out.
3. **Last known network fix** — only useful if Wi-Fi/data was on recently.
4. **Google Play Services fused location** — final fallback, only helps if
   there's connectivity right now.

Whichever source succeeds first is what gets texted back, and the reply
tells you which one it was (e.g. `[GPS, ~8m]`) so you know how trustworthy
the fix is.

**Caveats to know:** phone must have GPS/location services turned on in
Settings (the app can't enable that toggle for you); it must have a clear-ish
view of sky (GPS is much slower or fails indoors/underground); and if the
device is somewhere with truly zero satellite visibility, it'll fall through
to the last-known-location fallbacks instead, which may be stale.

## Known limitations (real Android constraints, not bugs)
- **Mobile data cannot be toggled programmatically** on unrooted, non-system
  apps since Android 5.0 — there's no public API for it anymore. This app
  doesn't try to, and doesn't need to — see above.
- **Not Play-Store-publishable.** Background SMS access + background
  location together violate Play's policy for regular apps. This is
  sideload-only (install the APK directly), which is fine for a personal
  anti-theft tool on your own device.
- **Android 12+ battery/App Standby** can still delay background work even
  with optimization disabled for the app specifically. If reliability
  matters a lot, consider also enabling "unrestricted" battery usage in
  Settings > Apps > Find My Phone > Battery.
- If the SIM has no signal (phone truly off, dead, or SIM removed), nothing
  can reach it — this only works while the device is powered on and has
  cellular signal.

## Safety notes
- Only install this on a device you own, or one you have the explicit,
  ongoing consent of the owner to install it on. Silently installing
  location-tracking software on someone else's phone without their
  knowledge is illegal in most jurisdictions (stalkerware/wiretapping laws)
  regardless of your relationship to them.
- Keep the keyword secret and don't reuse it elsewhere — treat it like a
  password.
- Consider changing the keyword periodically from the in-app screen.
