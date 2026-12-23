# CJ JIBON LIVE MATRIX — Android project

This project wraps the current HTML prototype and embedded founder poster in an Android WebView app.

## Build with GitHub Actions
The workflow builds the Android `:app` module on pushes to `main`, pull requests,
or manual runs from the **Actions** tab. Download the
`CJ-JIBON-LIVE-MATRIX-debug-apk` artifact from a successful run and extract
`app-debug.apk`.

The Android project is under `app/`; the original root-level source and design
files are retained.

Package: `com.cjjibon.livematrix`
Version: `1.0.0`

## Current scope
The Matrix animation, poster, dashboard, browser-local notes, and file picker/preview are included.
The Security section requires PIN setup on first use and PIN verification each time it is opened. The PIN is encrypted using AES-GCM with a key held by Android Keystore; only the encrypted PIN record is stored in app preferences. PIN changes and removal are available after unlocking. Leaving Security locks it again, and PIN authorization is not restored after an app process restart.

The PIN protects access to the Security section in this app; selected files remain session-only and are not an encrypted file vault. This is a debug build and is not signed for Play Store release.


## Launcher poster
The supplied launcher icons and poster are retained. The HTML prototype embeds
the founder poster, and the Android app loads that prototype from its assets.
