# SubCast

Two Android apps in one project:

| App | Folder | Runs on |
|-----|--------|---------|
| **SubCast TV** | `tv/` | Android / Google TV (Android 8+, tested target: Android 11) |
| **SubCast Remote** | `phone/` | Android phone (Android 8+) |

The phone picks a video + subtitle, finds the TV on the same Wi-Fi (NSD / mDNS),
and the TV plays the video straight from a tiny HTTP server inside the phone app.

## Download the APKs

Every push builds both APKs with GitHub Actions.

* **Easiest:** open the **Releases → "Latest build"** page of this repo and tap the APK:
  * TV: `https://github.com/786byte/Better-Cast/releases/download/latest/SubCast-TV.apk`
  * Phone: `https://github.com/786byte/Better-Cast/releases/download/latest/SubCast-Remote.apk`
* Or: **Actions** tab → latest "Build APKs" run → **Artifacts** → `SubCast-APKs` (a zip).

## How it works

* **TV** opens a control port (8765), announces itself as `SubCast-<code>` with
  NSD, and shows the code + IP on screen.
* **Phone** finds the TV, connects to port 8765 and sends simple text commands
  (one per line, TAB-separated):
  `LOAD <videoUrl> <subUrl>`, `PLAY`, `PAUSE`, `SEEK <ms>`, `SEEKBY <ms>`,
  `SPEED <0.5..2>`, `SUBS on|off`, `DELAY <ms>`, `STOP`.
  The TV answers with `STATUS` lines twice a second.
* **Phone** serves the files on port 8080 (`/video`, `/sub`) with Range
  support so seeking works.
* **Subtitles** (.srt / .vtt, UTF-8 or Windows-1252) are parsed by the TV app and
  drawn in a big white box, so the delay can be changed instantly.

## TV remote buttons (while playing)

OK / Play-Pause = pause/play · Left/Right = -/+10 s · Back = stop.
