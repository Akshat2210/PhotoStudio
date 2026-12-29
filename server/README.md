# Gurukripa photo server

A standalone Node.js service for storing item photos on a desktop and serving them to authorized clients. It does not modify the accounting application or its MySQL database.

## What it does

- Receives an original JPEG, PNG or WebP image from an Android app or another HTTP client using a multipart upload.
- Preserves the uploaded original, makes a small WebP thumbnail, and stores an optional Design ID alongside photo metadata in a local SQLite index.
- Lists photos, filters by exact Design ID, and serves original images and thumbnails.
- Lets a client assign or change a photo's Design ID. No inventory lookup or verification is performed yet.
- Requires a bearer token for all `/api` endpoints. The `/health` endpoint returns only a basic status.

This is a first server, not the Android app. Photo editing, price and QR overlays, label generation, user accounts, deletion, automatic backup, and MySQL integration are not implemented. Originals may contain camera EXIF metadata, including location; review this before sharing photos externally.

## Requirements and storage

- Node.js 24 or newer. Dependencies are locked in `package-lock.json`; install with `npm ci` when moving the project to another computer.
- By default, the SQLite index and files are under `storage/` inside this server folder. Set `PHOTO_STORAGE_DIR` to a writable absolute path to use a dedicated drive or folder.
- Files and the index are a single data set. Stop the server before copying the entire storage folder for backup; keep it alongside the corresponding accounting database backup. Test restoring both on a separate machine or sample database. SQLite may also create `-wal` and `-shm` files while running; do not copy only the main database file while the server is active.
- The service does not clean up orphaned files after a sudden power loss. Do not delete files based only on a filename; investigate and back up first.
- Restrict Windows access to the storage folder and private key to the people and service account that need them. The API token does not protect files from someone who can read them directly on the desktop.

## Start on the desktop

Open PowerShell in this folder. Generate a random token once, store it securely, and use the same value when restarting the server and configuring the Android app. Anyone with the token can read, upload and relink photos.

```powershell
npm ci
$env:PHOTO_API_TOKEN = node -e "process.stdout.write(require('node:crypto').randomBytes(32).toString('hex'))"
# Display it locally once and save it securely; do not share it in chat or commit it.
$env:PHOTO_API_TOKEN
npm start
```

On later starts, set `$env:PHOTO_API_TOKEN` to the **same saved token** before running `npm start`. The token is supplied by the environment and is not stored by this service. To rotate it, stop the server, choose a new token, restart, and update every client. Stop the server with Ctrl+C. It does not install or start a Windows service automatically.

The default address is `http://127.0.0.1:3847`, reachable only from the desktop. A phone cannot use `127.0.0.1` to reach the desktop: on the phone that address means the phone itself.

## Access from Android on the shop network

Use HTTPS and a certificate that the Android app trusts. Configure the desktop firewall and network separately, limiting access to the trusted shop network. The server intentionally refuses to bind outside localhost without TLS unless the explicit test-only override below is set.

```powershell
$env:PHOTO_HOST = '0.0.0.0'
$env:PHOTO_PORT = '3847'
$env:PHOTO_TLS_CERT = 'C:\path\to\server-certificate.pem'
$env:PHOTO_TLS_KEY = 'C:\path\to\server-private-key.pem'
# Set PHOTO_API_TOKEN to the saved token in this same PowerShell session.
npm start
```

Use the desktop's reachable address or hostname in the Android app, not `0.0.0.0`. A certificate must match that address or hostname and be trusted by the client. Protect the private key and do not disable certificate verification in the app.

For a temporary experiment on a trusted private network only, `PHOTO_ALLOW_INSECURE_LAN=1` permits HTTP with a non-loopback `PHOTO_HOST`. HTTP exposes both the token and photos to the network; this is not suitable for production or public internet access. Do not forward the port to the internet. The service provides a shared token, not individual user accounts or roles.

## API

Send `Authorization: Bearer <token>` on every `/api` request. JSON responses use `{ "error": { "code": "...", "message": "..." } }` for errors. Paths in responses are relative to the configured server address.

| Method and path | Purpose |
| --- | --- |
| `GET /health` | Basic server status; no token required. |
| `POST /api/photos` | Multipart upload: file field `photo`, optional text field `designId`. |
| `GET /api/photos?designId=ABC&limit=30&offset=0` | List photos; `designId` is optional and is an exact text match. Limit is 1–100. |
| `GET /api/photos/{id}` | Photo metadata and relative image URLs. |
| `GET /api/photos/{id}/original` | Original uploaded bytes. |
| `GET /api/photos/{id}/thumbnail` | WebP thumbnail. |
| `PATCH /api/photos/{id}` | JSON `{ "designId": "ABC" }` to link/relink, or `null` to unlink. |

Uploads allow one JPEG, PNG or WebP image, up to 12 MiB and 40 million pixels. The server inspects and decodes the image rather than trusting the supplied filename or MIME type. Design IDs are optional text up to 50 characters, so leading zeroes are retained. Uploads get random server-generated IDs and filenames. Existing photos are never replaced by an upload. A retry after a lost response can create a second photo; automatic deduplication is not implemented.

Example from the desktop in a second PowerShell session, after setting the same token:

```powershell
curl.exe -H "Authorization: Bearer $env:PHOTO_API_TOKEN" `
  -F "designId=00017" -F "photo=@C:\path\to\item.jpg" `
  http://127.0.0.1:3847/api/photos
```

The returned `photo` object contains `id`, `designId`, dimensions, byte count, MIME type, creation time, `originalUrl`, and `thumbnailUrl`. Android clients should send the token header when requesting image URLs too; the images are not public.

## Verification and maintenance

Run `npm test` for isolated API tests. Keep Node.js and dependencies updated, check dependency advisories, and retest after updates. Monitor disk space; large originals can fill the drive. There is no server-side billing, image-recognition, or access-control integration yet.
