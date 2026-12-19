# Nexie

Give your phone a task in plain English, or say it out loud. Nexie (powered by Gemini) reads the screen and taps, types and scrolls for you. It floats over your apps as a panel, searches the web itself, handles notifications, runs scheduled tasks and shows live device stats.

## Build the APK
**No PC tools (GitHub Actions):** push to GitHub (branch `main`) and download the `Nexie-apk` artifact. To publish a signed release, configure the repository secrets `NEXIE_KEYSTORE_BASE64`, `NEXIE_STORE_PASSWORD`, `NEXIE_KEY_ALIAS`, and `NEXIE_KEY_PASSWORD`. The workflow attaches `Nexie-v1.0.apk` to a release created from tag `v1.0`.
**Android Studio:** open the folder and sync. To sign release builds, set `NEXIE_STORE_FILE`, `NEXIE_STORE_PASSWORD`, `NEXIE_KEY_ALIAS`, and `NEXIE_KEY_PASSWORD` in the build environment before building.

## First run
1. Nexie app > Settings: paste your Gemini API key, Save (default model `gemini-3.5-flash-lite`).
2. Home tab: *Allow display over other apps*, then *Turn on Nexie in Accessibility*.
   Android 13+: App info > ⋮ > **Allow restricted settings** first (sideloaded apps).
3. Permissions tab: grant what you want (microphone, notification access, background, exact alarms, brightness, Do Not Disturb).
   Huawei/Honor: also set Nexie's App launch to *Manage manually*.
4. Tap **Launch Nexie**. Tap the moon bubble anywhere to open the panel; tap 🎤 to talk.

## Safety
- Nexie must ask (Allow/Deny popup) before sending, buying, deleting, replying to a notification or creating a schedule.
- Scheduled runs are unattended, so anything needing approval is skipped.
- Settings > "Ask me before every action" for full manual control.
- A ■ Stop pill is on screen whenever a task runs.
- Screen text, web results and notifications are treated as untrusted data, but prompt injection is never fully solved.
