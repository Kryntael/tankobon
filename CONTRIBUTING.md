Thanks for your interest in contributing to Tankobon!

Tankobon ([Kryntael/tankobon](https://github.com/Kryntael/tankobon)) is a privacy-focused, local-file-only, volume-based manga and EPUB reader for Android. Please read the [README](./README.md) before proposing changes.

# Code contributions

Pull requests are welcome!

If you're interested in taking on an open issue, please comment on it so others are aware.
You do not need to ask for permission nor an assignment.

## Prerequisites

Before you start, please note that the ability to use the following technologies is **required** and that existing contributors will not actively teach them to you.

- Basic [Android development](https://developer.android.com/)
- [Kotlin](https://kotlinlang.org/)

### Tools

- [Android Studio](https://developer.android.com/studio)
- Emulator or phone with developer options enabled to test changes.

## Building

```
./gradlew assembleDebug
```

# Forks

Forks are allowed so long as they abide by [the project's LICENSE](./LICENSE).

When creating a fork, remember to:

- To avoid confusion with other apps:
    - Change the app name
    - Change the app icon
    - Change or disable the [app update checker](./app/src/main/java/eu/kanade/tachiyomi/data/updater/AppUpdateChecker.kt)
- To avoid installation conflicts:
    - Change the `applicationId` in [`build.gradle.kts`](./app/build.gradle.kts)
