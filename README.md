# ChessVision

ChessVision is an offline Android chess analysis and floating overlay assistant built with Kotlin, Jetpack Compose, Material 3, ONNX Runtime, and Stockfish 19.

## Features

- **Floating Overlay Assistant (`overlay/` & `runtime/`)**:
  - **Draggable Floating Bubble**: Stays above other chess apps (Chess.com, Lichess, etc.) with a turn-indicator badge (`White` / `Black`).
  - **Tap-to-Analyze Flow**: Hides existing arrows, waits 2 display frames for a clean capture, grabs the latest `MediaProjection` frame, runs offline board recognition, validates the position, and evaluates with Stockfish (`MultiPV 3`).
  - **Ranked MultiPV Arrows (`MoveArrowsOverlayView`)**: Draws up to 3 candidate moves directly over the detected board in screen coordinates — **thick blue** (#1 best), **yellow** (#2), and **red** (#3), including L-shaped knight arrows and softmax probability percentage badges (summing to 100%).
  - **Touch-Transparent Arrow Layer**: Uses `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` so taps on the chessboard pass straight through to the underlying game.
  - **Long-Press Quick Menu**: Long-press the bubble to flip board orientation (`White Bottom` / `Black Bottom`), toggle active side to move (`White` / `Black`, persisted in `AppSettings`), clear arrows, or close the overlay.
- **Automatic Re-analysis (`overlay/`)**:
  - **Background Position Watcher**: Polls the captured board on an interval (800–5000 ms, default 1200 ms) and re-runs the analysis automatically whenever the position changes.
  - **Stability Gate**: A position must be recognized identically twice in a row before it triggers an analysis, so a board captured mid-animation does not cause a wasted search.
  - **Minimal Overlay Flicker**: The bubble and arrows are hidden only while the frame is grabbed (~80 ms) and restored immediately, then recognition runs on the already captured clean bitmap.
  - **Controls**: Enable/disable in Settings (`Auto analisis ulang`) or from the quick menu (`Auto Analisis: Aktif/Nonaktif`).
- **Opening Book (`book/`)**:
  - Ships `app/src/main/assets/opening_book.tsv` with **2,723 positions** and ~8,200 continuations, weighted by how often each move was actually played.
  - Data is aggregated from the public **Lichess masters database** through the Lichess Opening Explorer API; FEN keys use exactly the same shape ChessVision composes at runtime, so lookups are exact map hits.
  - Book arrows render in **green** and appear instantly with the real game frequency, then get replaced by the blue/yellow/red Stockfish arrows once the search finishes. The ECO code and opening name are surfaced as a toast.
  - Optional per-rating bands (for example `1500-1800`) can be generated with a Lichess API token via `tools/build_opening_book.py`; lookups fall back to the unfiltered band automatically.
- **Local Stockfish 19 Engine (`engine/`)**:
  - Bundles **Stockfish 19** (`sf_19`) locally on-device for `arm64-v8a` via UCI (`app/src/main/jniLibs/arm64-v8a/libstockfish.so`, downloaded and SHA-256 verified during Gradle `preBuild`).
  - Supports `MultiPV` parsing (`depth`, `score cp/mate`, `pv`) and softmax probability scoring across candidate moves.
- **Offline Board Recognition (`recognition/` & `core/`)**:
  - Ports **Fenshot**'s board detection (`BoardDetector`), tile extraction (`TileExtractor`), orientation resolution, and FEN composition (`FenComposer`, `FenPosition`, `SquareContent`) into pure Kotlin.
  - Runs 13-class piece classification via **ONNX Runtime Android** (`com.microsoft.onnxruntime:onnxruntime-android:1.24.3`) using `app/src/main/assets/chess-tiles-v2.onnx`.
- **In-App Analysis & Editor (`ui/`)**:
  - Interactive 8×8 board with low-confidence highlights, manual square editor, undo/reset, sample FEN testing, and `SharedPreferences`-persisted settings (`AppSettingsRepository`).

## How to Use Overlay Mode

1. Open **ChessVision** and tap **Start Capture** to grant Android screen-capture consent (`MediaProjection`).
2. Tap **Grant & Start Overlay** (or **Start Floating Overlay**). If prompted, enable **Display over other apps** for ChessVision in Android Settings and return to the app.
3. Switch to **Chess.com**, **Lichess**, or another chessboard app. Drag the floating bubble to any convenient edge of the screen.
4. **Long-press** the bubble whenever you need to toggle the active turn (**Giliran: Putih / Hitam**, since turn order cannot be inferred from a static board screenshot) or flip board orientation.
5. **Tap** the bubble to capture the current board and draw the top 3 Stockfish move arrows with percentage labels directly over the board.
6. Leave **Auto analisis ulang** enabled (Settings) and the overlay keeps itself up to date: whenever the position on screen changes, it re-analyzes and refreshes the arrows without another tap.
6. *Android 14+ note*: Screen-capture consent is scoped per session by Android; if capture stops or expires, tapping the bubble redirects you back to ChessVision to re-grant capture consent.

## Required Permissions

- **`SYSTEM_ALERT_WINDOW` (Display over other apps)**: Required by `OverlayService` (`WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`) to display the floating bubble, quick menu, and touch-transparent arrow layer above other apps.
- **`MediaProjection` + `FOREGROUND_SERVICE_MEDIA_PROJECTION`**: Required by `ScreenCaptureService` (granted interactively via system consent per session) to read the chessboard on screen.
- **`FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_SPECIAL_USE`**: Keeps `OverlayService` active while you play in another chess app.
- **`POST_NOTIFICATIONS` (Android 13+ / API 33+)**: Displays the ongoing foreground service notifications with quick **Stop** actions.

## License & Attribution

This repository is licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) — because **Stockfish 19** (GPL-3.0) is bundled in the application.

- **Stockfish 19**: GNU General Public License v3.0 (GPL-3.0). See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and `app/src/main/assets/STOCKFISH_COPYING.txt`.
- **Fenshot** (`chess-tiles-v2.onnx` and recognition algorithms): MIT License (Copyright (c) 2026 SORTINO LABS S.R.L. / kibitzo.com), with board detection derived from `Elucidation/tensorflow_chessbot` (MIT). See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and `app/src/main/assets/FENSHOT_LICENSE.txt`.
- **ONNX Runtime Android**: MIT License.
- **Opening book data**: aggregated from the public [Lichess](https://lichess.org) masters database through the [Lichess Opening Explorer API](https://explorer.lichess.ovh/masters). Only aggregate move frequencies and ECO opening names are stored; no games, player data, or identifiers are included.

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

4. Download prebuilt APK from CI:
   Every push/PR run of `.github/workflows/android.yml` (**Android CI**) uploads the debug APK artifact named **`ChessVision-debug-apk`** containing `app-debug.apk`.

5. Install on a connected Android device (Android 8.0+ / API 26+):
   ```bash
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```
