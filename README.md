# NetFlicks

NetFlicks is a standalone Android phone app. Its interface is built from the React source in this repository and packaged inside the APK. Search and detail requests run on the phone through an Android bridge; no Node server or hosted frontend is required after installation.

The app includes preset JSON catalog feeds and accepts compatible MacCMS collection APIs. Availability and playback depend on the feeds and stream hosts being reachable from the phone. Executable TVBox spiders are not supported.

## Build

Requirements: Node.js 24, Android SDK, and JDK 21. If you use mise, `android/.mise.toml` selects the required JDK.

```bash
npm ci
npm run android:apk
```

Install [`android/app/build/outputs/apk/debug/app-debug.apk`](android/app/build/outputs/apk/debug/app-debug.apk) on an Android 8.0+ phone. The native project lives in `android/`.

Settings contains the Android background audio switch. When enabled, Media3 continues playback while the screen is locked and disables video and text tracks while selecting a low bitrate audio stream where available.

## Source attribution

The frontend started from the open source KVideo project by KuekHaoYang. NetFlicks retains the original project's license in [`LICENSE`](LICENSE). This repository is an Android phone adaptation with local request handling and NetFlicks branding.
