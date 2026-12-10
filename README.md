# Nexie

Give your phone a task in plain English. Nexie (powered by Gemini) reads the screen and taps, types and scrolls for you. It floats over your apps as a panel and shows live device stats.

## Build the APK
**No PC tools (GitHub Actions):** push this folder to a GitHub repo (branch `main`) > Actions > *Build APK* > download `PhoneAgent-apk` > unzip > `app-debug.apk`.
**Android Studio:** open the folder, sync, Build > Build APK(s).

## First run
1. Open Nexie > Settings, paste your Gemini API key, Save (default model: `gemini-3.6-flash`).
2. Home tab > *Allow display over other apps*.
3. Android 13+: Settings > Apps > Nexie > ⋮ > **Allow restricted settings**, then *Turn on Nexie in Accessibility*.
4. Huawei: set Nexie's battery mode to manual and allow background activity.
5. Tap **Launch Nexie**. Tap the moon bubble anywhere to open the panel.

## Safety
- Nexie must ask (Allow/Deny popup) before sending, buying, deleting, etc.
- Settings > "Ask me before every action" for full manual control.
- A ■ Stop pill is always on screen while a task runs.
- On-screen text is treated as untrusted data, but prompt injection is never fully solved; watch it while it works.
