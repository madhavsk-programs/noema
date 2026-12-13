# family-app: NOEMA (parents, grandparents, caregivers)

A native Android app in **Kotlin + Jetpack Compose**. The same app serves every role; the signed-in person's role decides what they see and can do (see the roles table in the main README). The package is `app.noema.family`, which matches the Firebase project.

## Screens
- **Sign in**: server address and email/password.
- **Now**:
  - a live status card: crying, asleep, awake or camera blocked; which room the baby is in; whether an adult is with them
  - open alerts
  - room phones with battery, **Live** and **Rewind**
  - soothe controls: lullaby, white noise, shush, stop, night light
  - **Add a room phone** (QR code)
- **Caregiver Now** (role `caregiver`): a simpler, larger screen with alerts first and "All calm" when nothing is happening.
- **Timeline**: the last 24 hours of crying, sleep, safety events, feeds, diapers, medicine and alerts, with event photos. Updated live.
- **Alerts**: each alert with what was observed vs. usual, how sure NOEMA is, the photo, **Watch clip**, and **"I'm with the baby"**.
- **Live**: WebRTC video and sound from a room phone, with **hold to talk**. TalkBack users double-tap to toggle instead.
- **Rewind**:
  - pick a moment from the last 1–4 hours with a slider, "1 min earlier/later" buttons, or **Jump to an event**
  - the room phone uploads only that minute, and it plays in the app
- **Settings**:
  - read alerts aloud, larger text, app language (English / हिन्दी)
  - privacy controls (photos, event clips, Rewind hours)
  - **what left the room phones** in the last 24 h
  - demo: make a room phone analyse a recorded video
  - sign out

## Accessibility
- Every touch target is at least 48 dp, and primary buttons are 56 dp.
- Text colours meet WCAG AA or AAA on the cream background (contrast notes in `ui/Theme.kt`).
- Text follows the phone's font size, plus an extra **Larger text** option (+25%).
- TalkBack:
  - section titles are headings
  - the status card and alert banner are live regions, so changes are announced
  - switches are whole-row toggles
  - every icon that carries meaning has a description
- **Read alerts aloud** uses the phone's text-to-speech in the app language.
- The full UI is available in **Hindi** (`res/values-hi`).

## Push alerts
Firebase settings are read at build time from `../secrets/google-services.json` (git-ignored) into `BuildConfig`, so no Google Services Gradle plugin is needed. Without the file the app still works; alerts then arrive only while it's open.

## Build and install
You need JDK 17+, the Android SDK, and a `local.properties` file containing `sdk.dir=C\:\\Android\\sdk`.
```
gradlew :app:assembleDebug
gradlew :app:installDebug
```
On a real phone, set the server to the laptop's Wi-Fi IP (e.g. `http://192.168.1.10:8000`), not `localhost`.
