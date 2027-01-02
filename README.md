# Walk It All

An Android app that colours in the streets you have walked. Streets you have not walked are grey. Pick a
district or draw an area to see what percentage of its streets you have covered.

- **Records by itself.** Android tells the app when you start walking; only then does GPS come on. Recording
  stops after six minutes without movement, after two if you never really set off, or when you get on a bike
  or into a vehicle.
- **Counts by distance.** Walking half a street gives you half its length.
- **Treats a divided road as one.** Walking either side colours both, and its length counts once.
- **Counts what is right beside you.** A path within 20 m of a street, or a street within 15 m of another, is
  walked along with it, since GPS cannot tell them apart.
- **Counts streets and footpaths.** Motorways, slip roads, overpasses with a street-level road beside them, private
  roads, driveways and parking aisles are left out. So are separately mapped pavements, which would count their
  street twice. The rules are in
  [`RoadFilter.kt`](core/src/main/kotlin/dev/walkitall/core/RoadFilter.kt).
- **Stays on your phone.** Walks, areas and road data are in a local database. Backup goes to a private folder
  in your own Google Drive.

Needs Android 10 or later, with Google Play services.

## Build and install

With [Android Studio](https://developer.android.com/studio): open this folder, connect your phone, press Run.
From a terminal with the Android SDK installed: `./gradlew :app:installRelease`.

Android only installs an update over an app signed with the same key. Until you set one, builds use the debug
key of whichever computer made them, so an APK from another computer will not install over yours. For a key of
your own, make it once and keep it somewhere safe:

```sh
keytool -genkeypair -keystore walkitall.keystore -alias walkitall -keyalg RSA -keysize 4096 -validity 20000 -dname CN=WalkItAll
export WALKITALL_KEYSTORE=$PWD/walkitall.keystore WALKITALL_KEYSTORE_PASSWORD=...
```

To have GitHub sign with that key, add two repository secrets (**Settings > Secrets and variables > Actions**):
`KEYSTORE_BASE64`, the output of `base64 -w0 walkitall.keystore`, and `KEYSTORE_PASSWORD`. Every push to `main`
then publishes a signed release. Without the secrets, GitHub only builds a test APK (Actions tab, latest run).

### Automatic updates

Install [Obtainium](https://github.com/ImranR98/Obtainium/releases/latest) on the phone and add this
repository's address. It installs Walk It All and keeps it up to date from the releases.

### On the phone

Choose **Allow all the time** for location: walks start while the app is closed. Some makers
(Samsung, Xiaomi, OnePlus and others) stop background apps; if walks go missing, set the app's battery use to
**Unrestricted** in the system settings.

## Set up Google Drive backup

Google only lets an app use Drive once its owner has registered it. This is free and done once.

1. In the [Google Cloud console](https://console.cloud.google.com/), create a project.
2. Under **APIs & Services > Library**, enable the **Google Drive API**.
3. Set up the **OAuth consent screen** for **External** users. Add the scope
   `https://www.googleapis.com/auth/drive.appdata`, then **publish** the app. (Left in testing, it only works for
   accounts you list as test users.)
4. Under **Credentials**, create an **OAuth client ID** of type **Android**, with package name `dev.walkitall.app`
   and the SHA-1 of the key that signs your build. `./gradlew :app:signingReport` shows it, and each GitHub release lists its own.
5. In the app: **Settings > Back up to Google Drive**.

Nothing needs copying into the code. Backing up merges in both directions, so turning it on with a new phone
restores your walks, and an empty phone never overwrites a backup. Road data is not in the backup; it is
downloaded again.

## How it works

| Part | What it does |
| --- | --- |
| `core` | Plain Kotlin, no Android: matching GPS to streets, measuring areas, reading OpenStreetMap data, the backup format |
| `app` | Recording, SQLite storage, background work, Drive, and the screens (Jetpack Compose and MapLibre) |

After a walk, a hidden Markov model finds the likeliest route along the streets through all the readings, not
just the nearest street to each. The raw readings are kept, so walks can be matched again when the map changes
(**Update roads** on an area).

Roads and district outlines come from the public [Overpass API](https://overpass-api.de/); the background map
from [OpenFreeMap](https://openfreemap.org/). To fetch them, the app sends which map squares it needs and the
places you tap. It never sends your tracks.

### Diagnostics

Test builds keep a log of speed, warnings, crashes and recording, which **Settings > Download report**
saves in the phone's Downloads folder. It leaves out positions and place names, and nothing is sent by itself. For a production build, set
`walkitall.diagnostics=false` in `gradle.properties`.

### Known limits

- The first minute or so of a walk can be missed, because Android takes that long to notice walking.
- A road with separate carriageways is two lines in OpenStreetMap, and you walk one at a time.
- Among dense stairways and lanes, or tall buildings, GPS can put you on the neighbouring path.

Tests: `./gradlew :core:test :app:testDebugUnitTest`

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), ODbL.
