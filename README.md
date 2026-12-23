# CJ JIBON LIVE MATRIX — Android project

This project wraps the current HTML prototype and embedded founder poster in an Android WebView app.

## Build with GitHub Actions
The workflow builds the Android `:app` module on pushes to `main`, pull requests,
or manual runs from the **Actions** tab. Download the
`CJ-JIBON-1.0.1-debug-apk` artifact from a successful run and extract
`app-debug.apk`.

The Android project is under `app/`; the original root-level source and design
files are retained.

Package: `com.cjjibon.livematrix`
Version: `1.0.1` (version code `2`)

## Current scope
The Matrix animation, poster, dashboard, browser-local notes, and Documents file picker/preview are included. The Tools screen adds QR generation/scanning, secure non-persisted password generation, an explicitly user-operated clipboard manager, and an on-demand Cloudflare network speed test.
The Security/Privacy section is gated by a 4- or 6-digit PIN encrypted with an AES key stored in Android Keystore. Existing PINs are retained; the setup flow appears only when no PIN has been configured. Leaving the section locks it again. The PIN can be changed or removed from its settings. It imports photos and videos through Android's system picker and copies them into the app's private, no-backup storage. It includes in-app viewing/playback, video thumbnails, and a recoverable Trash. Removing an item from the library does not delete the original or the private copy.

Private media is app-private but is not encrypted. Clipboard text is read only after the user taps Paste; there is no clipboard monitoring. Camera access is requested by the scanner only when scanning starts. The speed test transfers up to 12 MB only after the user starts it. This is a debug build and is not signed for Play Store release.


## Launcher poster
The supplied launcher icons and poster are retained. The HTML prototype embeds
the founder poster, and the Android app loads that prototype from its assets.
