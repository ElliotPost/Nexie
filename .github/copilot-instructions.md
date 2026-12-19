# Instructions for Copilot

This is the Nexie Android app. The build is already configured and working.

- Do NOT edit `app/build.gradle.kts`, `build.gradle.kts`, `settings.gradle.kts` or anything in `.github/workflows/`.
- Do NOT add signing config to Gradle. The workflow signs the APK using `signing/nexie.jks.b64`.
- Do NOT delete `signing/nexie.jks.b64`.
- If a build fails, report the error instead of changing build files.
