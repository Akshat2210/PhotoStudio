# Gurukripa Photo Studio — Android prototype

An Android Studio project for local jewellery-photo drafts, editing and the standalone photo server. This is a first version for testing, not a production release.

## Open in Android Studio

1. Extract the source archive if using the delivered ZIP. In Android Studio choose **Open** and select the folder containing `settings.gradle` and `gradlew.bat`.
2. Let Android Studio sync the included Gradle wrapper. The project uses Android Gradle Plugin 9.5.3, Gradle 9.6.0, a compatible JDK (Android Studio's bundled JDK works), Android SDK Platform 37 and build tools installed by Android Studio. Network access may be needed to download missing components.
3. Run the `app` configuration on an emulator or Android device. Minimum supported version is Android 8.0 (API 26). The separately supplied debug APK is for testing and is signed with a debug key; it is not a Play Store release.

Command line on Windows, with a compatible `JAVA_HOME` and `ANDROID_HOME` configured:

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest
.\gradlew.bat connectedDebugAndroidTest
```

The connected test command needs a running emulator or device and installs the app and its test package there.

## Connect the photo server

Start and configure the standalone desktop photo server separately; see its own README. In the app, open **Server setup**, enter an `https://` address and the server's bearer token, save, then test the connection. The address must identify the desktop on the shop network; `localhost` on the phone refers to the phone. The server certificate must be valid for that host and trusted by Android. The app uses the platform's normal TLS verification and disallows cleartext HTTP; it does not bypass certificate errors. Android's default trust configuration may not trust a certificate merely because it was installed by a user, so plan a proper trusted-certificate setup before real-device integration.

The token is encrypted with a key held by Android Keystore. App backup is disabled so credentials and private drafts are not automatically included in Android application backups. Keep a separate secure copy of your server token; the app does not create or administer it.

## Current workflow

- Capture through the installed camera app or select an image using Android's document picker. The original file is copied into app-private draft storage and kept intact there.
- Open **Local drafts**, enter a Design ID, scan a code by taking a camera photo, or generate a proposed ID. A proposal is not verified or created in inventory. The server also does not verify entered IDs.
- Edit with center-crop presets, 90-degree rotation, horizontal flip, brightness, contrast, saturation and warmth. Undo/redo is available during the current editing session; reopening a draft restores its current state, not the history stack.
- Add text, a styled price label and a QR code. Tap **Price**, **Text** or **QR** to open its editor, enter the details and apply them. In the price editor, press Enter to put the price on multiple lines. Drag on the photo to move the selected overlay, and use two fingers to resize or rotate it. Scroll the page outside the photo area. QR content is the configured identifier prefix plus Design ID. The built-in QR test checks generated content; test the exported result and printed tag with the intended physical scanner too.
- Preview before/after, save a JPEG to the phone, or upload the edited or original view. The app preserves the untouched original locally; exports/uploads are re-encoded JPEGs with camera metadata removed and a maximum long edge of 2048 pixels. The server receives each upload as a separate record. A price rendered into an image is a snapshot and is not connected to billing.
- Use **Server gallery** for exact Design ID search, paginated browsing, thumbnails, original preview and Design ID assignment. The Unlinked view filters the current page; continue to later pages to inspect more.
- Use **Photo categories** to browse nested categories, create and rename them, move them to another parent, or delete an empty category. Choose **Uncategorized photos** to organize existing uploads. Open a photo and choose **Move to category**; choose Uncategorized to remove its assignment. The server must be updated and restarted first.

## Recovery and limitations

- Drafts remain private to the installed app. Uninstalling the app removes them. Draft state is stored atomically; an interrupted upload is marked uncertain when reopened. Check the server gallery before retrying because the server does not deduplicate requests.
- The current server does not link an original and edited upload, store editable templates, check or create inventory Design IDs, manage billing prices, or provide deletion. The app does not claim otherwise. Add version/project relationships, editable overlay records, user/role controls, and inventory integration to the server before implementing those features as shared data.
- Camera code scanning uses a still image, not a live viewfinder. Crop is preset-based, and background removal is not implemented. Real-device usability, camera compatibility, photo quality, scanner/printed-code reliability and network behavior still require testing with shop hardware.
- The thumbnail gallery fetches photos in pages of 100. There is no background upload queue, automatic retry, photo deletion, Android backup/export of editable drafts, or multi-user conflict handling.
- Exports and uploads are separate actions. Saving a JPEG to the phone does not upload it. Importing large images and rendering exports use memory; test with the devices and photos intended for the shop.
- No accounting database, billing calculations, server exposure, or production data is changed by this project.

## Tests

JVM tests cover Design ID and QR content, export limit rules, QR round-trip, and upload preflight/server error handling. Emulator tests cover atomic draft reload, JPEG export and editor/home smoke behavior. These checks do not replace an end-to-end test against a configured HTTPS server or testing on the intended phone and scanner.
