# CJ JIBON LIVE MATRIX — Android project

This project wraps the current HTML prototype and embedded founder poster in an Android WebView app.

## Build with GitHub Actions
1. Create a GitHub repository and upload all files from this project.
2. Open the **Actions** tab.
3. Select **Build CJ JIBON APK** and press **Run workflow** (or push to `main`).
4. Open the completed workflow run and download the artifact `CJ-JIBON-LIVE-MATRIX-debug-apk`.
5. Extract the ZIP and install `app-debug.apk` on your Android phone.

Package: `com.cjjibon.livematrix`
Version: `1.0.0`

## Current scope
The Matrix animation, poster, dashboard, browser-local notes, and file picker/preview are included.
The Security screen is not a real encrypted vault or app-lock. This is a debug build and is not signed for Play Store release.


## Launcher poster
The exact supplied CYBER JIBON poster is included as the legacy launcher icon in all density folders and as the adaptive-icon foreground (scaled into Android safe area). The same poster remains embedded in the Home screen HTML.
