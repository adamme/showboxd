# Showboxd Project Instructions

- **Deploy to Pixel 9 Pro**: Whenever changes are completed in this project, always build the debug APK (`./gradlew assembleDebug`) and install the updated app onto the attached Pixel 9 phone (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).
- **Commit & Push to GitHub**: Whenever updates are made to Showboxd, always commit and push to the public GitHub fork (`origin` -> `adamme/showboxd`).
- **Keep Secrets Local**: Never commit `local.properties`, `app/keystore.properties`, API keys, tokens, or personal server URLs/credentials. Keep build-time defaults in gitignored `local.properties` and commit `local.properties.example`.
