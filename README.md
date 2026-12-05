# ChessVision

ChessVision is an Android chess analysis application built with Kotlin, Jetpack Compose, and Material 3.

## Milestone 1 — Project Foundation

This repository currently contains the Milestone 1 foundation:
- Minimalist dark Material 3 UI (`ChessVision` header, `Engine Offline` status indicator, responsive 8×8 chessboard placeholder, `Start Analysis` and `Settings` buttons).
- Modular package structure (`ui`, `core`, `engine`, `capture`, `recognition`) ready for upcoming milestones (MediaProjection screen capture, board recognition, FEN conversion, and local Stockfish analysis).
- Automated GitHub Actions CI pipeline building and testing the debug APK.

## Requirements

- JDK 17
- Android SDK (API 35, Minimum SDK 26)
- Gradle 8.11.1 (via included Gradle wrapper `./gradlew`)

## Build & Run

1. Clone the repository:
   ```bash
   git clone https://github.com/kkkenxy444-pixel/ChessVision.git
   cd ChessVision
   ```

2. Run unit tests:
   ```bash
   ./gradlew testDebugUnitTest
   ```

3. Build the debug APK:
   ```bash
   ./gradlew assembleDebug
   ```

   The generated APK will be located at:
   `app/build/outputs/apk/debug/app-debug.apk`

4. Install on a connected Android device (Android 8.0+ / API 26+):
   ```bash
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```
