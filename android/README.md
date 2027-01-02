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

Start and configure the standalone desktop photo server separately; see its own README. In the app, open **Server setup**, enter an `https://` address and the server's bearer token, save, then test the connection. The address must identify the desktop on the shop network; `localhost` on the phone refers to the phone. This project includes a public local CA certificate trusted specifically for `192.168.1.18`, the server's current Wi-Fi address. Use `https://192.168.1.18:3847` when the desktop is on that address. The app still verifies the certificate and hostname and disallows cleartext HTTP. If the desktop's address or local CA changes, update the certificate and app trust configuration before reconnecting; a router address reservation helps avoid address changes.

For a different server certificate, save the new server address and token, then select **Import CA certificate** and choose the public CA certificate exported from the desktop certificate manager. Compare the SHA-256 fingerprint with the desktop before confirming. An imported certificate is trusted only for that exact HTTPS host and port; the server certificate must still match the hostname or IP. **Remove imported certificate** restores the app's built-in trust configuration for that address. Do not import or transfer a private key.

Each phone also needs its own approved client certificate. Under **Server setup**, save the server address and API token, select **Create device request**, and save the request file. The key stays in Android Keystore. In the desktop certificate manager, use **Manage Android devices → Approve request**, enter a device name, and compare the public-key fingerprint with the phone before approving. Transfer the resulting public `device-bundle.pem` back to the same phone and choose **Import device certificate**. The app checks that it matches this phone's key. The server separately requires that the certificate remains registered and that the API token is correct. Client keys are scoped to the saved server origin; changing the address or reinstalling may require a new request and desktop approval.

The token is encrypted with a key held by Android Keystore. App backup is disabled so credentials and private drafts are not automatically included in Android application backups. Keep a separate secure copy of your server token; the app does not create or administer it.

## Current workflow

- Capture through the installed camera app or choose one or more images using Android's document picker. Each original is copied into its own app-private draft and kept intact there. When several images are chosen together, swipe the strip above the editor or use Previous/Next to move between them; edits are saved separately. Reopen a photo from Local drafts to return to its group. Uploads remain separate actions for each photo.
- Open **Local drafts**, enter a Design ID, scan a code by taking a camera photo, or generate a proposed ID. A proposal is not verified or created in inventory. The server also does not verify entered IDs.
- Edit with center-crop presets, 90-degree rotation, horizontal flip, brightness, contrast, saturation and warmth. Undo/redo is available during the current editing session; reopening a draft restores its current state, not the history stack.
- Add text, a styled price label and a QR code. Tap **Price**, **Text** or **QR** to open its editor. A new QR defaults to the Design ID followed by `_default`; enter a custom QR value or choose a saved one. The optional prefix is part of the encoded QR. Save a code explicitly or save an editable photo to register its code on the server. Scanning looks up registered and legacy codes; if lookup is unavailable or ambiguous, select or enter the design. Existing saved QR overlays retain their old value. In the price editor, press Enter to put the price on multiple lines. Drag on the photo to move the selected overlay, and use two fingers to resize or rotate it. Scroll the page outside the photo area. Test the exported QR and printed tag with the intended physical scanner.
- Preview before/after or save a JPEG to the phone. **Save editable photo to server** stores the untouched original, current edited JPEG, and editable settings together. Open a photo in the server gallery and choose **Open editable server photo** to create a local editable draft; save that draft to update the server copy. The original file can contain camera metadata, including location. The two older upload buttons still create separate, non-editable records, re-encoded without camera metadata. A price rendered into an image is a snapshot and is not connected to billing.
- Use **Server gallery** for exact Design ID search, paginated browsing, thumbnails, original preview and Design ID assignment. The Unlinked view filters the current page; continue to later pages to inspect more.
- Use **Photo categories** to browse nested categories, create and rename them, move them to another parent, or delete an empty category. Choose **Uncategorized photos** to organize existing uploads. Open a photo and choose **Move to category**; choose Uncategorized to remove its assignment. The server must be updated and restarted first.

## Recovery and limitations

- Drafts remain private to the installed app. Uninstalling the app removes them. Draft state is stored atomically; an interrupted upload is marked uncertain when reopened. Check the server gallery before retrying because the server does not deduplicate requests.
- Older separate uploads do not have editable layers and cannot automatically be paired. The server does not store shared editable templates, check or create inventory Design IDs, manage billing prices, or provide photo deletion. It has a shared token rather than user-level roles.
- Editable server saves reject stale revisions. If a save is not confirmed, its ID and exact image/settings snapshot remain with the local draft. Tap **Save editable photo to server** again when connected to check or retry that same save. If the draft changed meanwhile, save once more after the earlier save is confirmed. If the server has a newer version, the app retains the draft and requires review. Older pending saves made before recovery was added may require manual review. Keep backups of the entire server storage folder.
- Camera code scanning uses a still image, not a live viewfinder. Crop is preset-based, and background removal is not implemented. Real-device usability, camera compatibility, photo quality, scanner/printed-code reliability and network behavior still require testing with shop hardware.
- The thumbnail gallery fetches photos in pages of 100. There is no background upload queue, automatic retry, photo deletion, Android backup/export of editable drafts, or multi-user conflict handling.
- Exports and uploads are separate actions. Saving a JPEG to the phone does not upload it. Importing large images and rendering exports use memory; test with the devices and photos intended for the shop.
- No accounting database, billing calculations, server exposure, or production data is changed by this project.

## Tests

JVM tests cover Design ID and QR content, export limit rules, QR round-trip, and upload preflight/server error handling. Emulator tests cover atomic draft reload, JPEG export and editor/home smoke behavior. These checks do not replace an end-to-end test against a configured HTTPS server or testing on the intended phone and scanner.
