# ChessVision

ChessVision is an Android chess analysis application built with Kotlin, Jetpack Compose, and Material 3.

## Milestone 1 — Project Foundation

This repository currently contains the Milestone 1 foundation:
- Minimalist dark Material 3 UI (`ChessVision` header, `Engine Offline` status indicator, responsive 8×8 chessboard placeholder, `Start Analysis` and `Settings` buttons).
- Modular package structure (`ui`, `core`, `engine`, `capture`, `recognition`) ready for upcoming milestones (MediaProjection screen capture, board recognition, FEN conversion, and local Stockfish analysis).
- Automated GitHub Actions CI pipeline building and testing the debug APK.

## Milestone 2 — Local Stockfish Engine

- Integrates **Stockfish 19** (`sf_19`) locally on-device for `arm64-v8a` via the UCI protocol (`app/src/main/jniLibs/arm64-v8a/libstockfish.so`, automatically downloaded and SHA-256 verified during Gradle `preBuild`).
- Validates FEN positions before sending to the engine and parses `bestmove`, centipawn/mate evaluation (side-to-move perspective), `depth`, and principal variation (`pv`).
- Displays live engine status (`Engine Offline`, `Engine Initializing`, `Engine Ready`, `Engine Error`) and analysis results using a sample test FEN.

## Complete Pipeline (Screen Capture → Recognition → Stockfish)

- **Screen Capture (`capture/`)**: Official Android `MediaProjection` API with a dedicated `mediaProjection` foreground service (`ScreenCaptureService`), `VirtualDisplay`, `ImageReader`, rotation/resolution adaptation (`DisplayMetricsCompat`), notification stop controls, and staleness/interval throttling (`MediaProjectionScreenCaptureController`).
- **Core Recognition System (`recognition/` & `core/`)**: Ports **Fenshot**'s board detection (`BoardDetector`), tile extraction (`TileExtractor`), orientation resolution, and FEN composition (`FenComposer`, `FenPosition`, `SquareContent`) into pure Kotlin with temporal `FrameStabilizer` anti-animation gating.
- **Offline ONNX Inference**: Runs 13-class piece classification via **ONNX Runtime Android** (`com.microsoft.onnxruntime:onnxruntime-android:1.24.3`) using `app/src/main/assets/chess-tiles-v2.onnx` (`1.29 MB`, input `[64, 1024]`, output `[64, 13]`).
- **Interactive Board & Local Settings (`ui/`)**: 8×8 board displaying recognized pieces, live best-move arrow, low-confidence square highlights, tap-to-inspect confidence, manual orientation flip, player side toggle, review confirmation before manual Stockfish analysis, and `SharedPreferences`-persisted settings (`AppSettingsRepository`).
- **Continuous Player-Side Auto-Analysis & Floating Overlay (`engine/`, `overlay/`)**: Automatically re-analyzes whenever the board changes using progressive UCI streaming so your best-move arrow stays continuously visible (including while waiting for the opponent to move, without showing opponent best-move suggestions, and safely handling positions where you just delivered check). Draws a touch-through floating arrow and compact draggable control pill directly over external chess apps (`SYSTEM_ALERT_WINDOW`) with Porter-Duff alpha unblending (`OverlayArrowUnblender`) to prevent self-interference during `MediaProjection` capture.

## License & Attribution

- **Stockfish 19** is licensed under the GNU General Public License v3.0 (GPL-3.0). See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and `app/src/main/assets/STOCKFISH_COPYING.txt`.
- **Fenshot** (`chess-tiles-v2.onnx` and recognition algorithms) is licensed under the MIT License (Copyright (c) 2026 SORTINO LABS S.R.L. / kibitzo.com), with board detection derived from `Elucidation/tensorflow_chessbot` (MIT). See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and `app/src/main/assets/FENSHOT_LICENSE.txt`.
- **ONNX Runtime Android** is licensed under the MIT License.

## Requirements

- JDK 17
- Android SDK (API 35, Minimum SDK 26)
- Gradle 8.11.1 (via included Gradle wrapper `./gradlew`)
- Target device ABI: `arm64-v8a`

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
