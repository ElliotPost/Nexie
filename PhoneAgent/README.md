# Phone Agent

Give your phone a task in plain English; Gemini does it by reading the screen and tapping/typing/scrolling through an Android AccessibilityService. Includes a live device-stats dashboard.

## Build the APK
**Option A – no PC tools (GitHub Actions):** push this folder to a new GitHub repo (branch `main`). Open the *Actions* tab → *Build APK* → download the `PhoneAgent-apk` artifact → unzip → `app-debug.apk`.

**Option B – Android Studio:** open the folder, let it sync, Build ▸ Build APK(s).

## First run
1. Install the APK. Open Phone Agent ▸ Settings, paste your Gemini API key, Save.
2. Android 13+ blocks accessibility for sideloaded apps at first: Settings ▸ Apps ▸ Phone Agent ▸ ⋮ ▸ **Allow restricted settings**.
3. Settings ▸ Accessibility ▸ Phone Agent ▸ turn on.
4. Huawei: set battery to "Manage manually" for Phone Agent (allow background activity) so the service isn't killed.
5. Agent tab ▸ type a task ▸ Run. A red STOP button floats on screen the whole time.

## Safety
- The model must call `ask_user` (Allow/Deny popup) before sending, buying, deleting, etc.
- Settings has "Ask me before every action" for full manual control.
- On-screen text is treated as untrusted data in the system prompt, but prompt injection is never fully solved; watch it while it runs.
