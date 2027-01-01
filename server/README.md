# Gurukripa photo server

A standalone Node.js service for storing item photos on a desktop and serving them to authorized clients. It does not modify the accounting application or its MySQL database.

## What it does

- Receives an original JPEG, PNG or WebP image from an Android app or another HTTP client using a multipart upload.
- Preserves the uploaded original, makes a small WebP thumbnail, and stores an optional Design ID alongside photo metadata in a local SQLite index.
- Lists photos, filters by exact Design ID, and serves original images and thumbnails.
- Lets a client assign or change a photo's Design ID. No inventory lookup or verification is performed yet.
- Organizes photos in nested categories. Photos may belong to one category or remain uncategorized; image files are not moved.
- Stores editable photo projects with the untouched original, current edited image, and editor settings; revision checks protect against overwriting newer project edits.
- Associates each Design ID with its default `<Design ID>_default` QR value and optional additional custom values. Existing Design ID codes remain resolvable as legacy values.
- Requires a bearer token for all `/api` endpoints. The `/health` endpoint returns only a basic status.

The server stores editor settings supplied by the Android app, but does not itself render edits. Label generation, user accounts, photo deletion, automatic backup, and MySQL integration are not implemented. Originals may contain camera EXIF metadata, including location; review this before sharing photos externally.

## Requirements and storage

- Node.js 24 or newer. Dependencies are locked in `package-lock.json`; install with `npm ci` when moving the project to another computer.
- By default, the SQLite index and files are under `storage/` inside this server folder. Set `PHOTO_STORAGE_DIR` to a writable absolute path to use a dedicated drive or folder.
- Files and the index are a single data set. Stop the server before copying the entire storage folder for backup; keep it alongside the corresponding accounting database backup. Test restoring both on a separate machine or sample database. SQLite may also create `-wal` and `-shm` files while running; do not copy only the main database file while the server is active.
- The service does not clean up orphaned files after a sudden power loss. Do not delete files based only on a filename; investigate and back up first.
- Restrict Windows access to the storage folder and private key to the people and service account that need them. The API token does not protect files from someone who can read them directly on the desktop.

## Start on the desktop

Open PowerShell in this folder. Copy the example to `.env` if you do not already have one, then fill in the token and settings in a local editor. Never commit or share `.env`: anyone with its token can read, upload and relink photos. Restrict access to that file and any TLS private key.

```powershell
npm ci
if (-not (Test-Path .env)) { Copy-Item .env.example .env } else { Write-Host '.env already exists; it was not overwritten.' }
# Generate a token once and put it into PHOTO_API_TOKEN in .env.
node -e "console.log(require('node:crypto').randomBytes(32).toString('hex'))"
# Edit .env locally and save it before starting the server.
notepad .env
npm start
```

The server automatically loads `.env` from its own folder at startup. Values in the file take precedence over matching environment variables, including when a value is empty. For settings omitted from the file, environment variables and then built-in defaults are used. To use a different configuration file, set `PHOTO_ENV_FILE` to its path before starting; a missing explicitly specified file is an error. Use the same saved token when restarting and configuring the Android app. To rotate it, stop the server, choose a new token, restart, and update every client. Stop the server with Ctrl+C. It does not install or start a Windows service automatically.

The default address is `http://127.0.0.1:3847`, reachable only from the desktop. A phone cannot use `127.0.0.1` to reach the desktop: on the phone that address means the phone itself.

## Access from Android on the shop network

Use HTTPS and a certificate that the Android app trusts. Configure the desktop firewall and network separately, limiting access to the trusted shop network. The server intentionally refuses to bind outside localhost without TLS unless the explicit test-only override below is set.

Edit `.env`, using the actual certificate and key paths (forward slashes also work on Windows):

```dotenv
PHOTO_HOST=0.0.0.0
PHOTO_PORT=3847
PHOTO_TLS_CERT=C:/path/to/server-certificate.pem
PHOTO_TLS_KEY=C:/path/to/server-private-key.pem
```

Keep the saved `PHOTO_API_TOKEN` in `.env`, then run `npm start`. Do not replace a working `.env` with the example or regenerate the token unless you intend to reconfigure clients.

Use the desktop's reachable address or hostname in the Android app, not `0.0.0.0`. A certificate must match that address or hostname and be trusted by the client. Protect the private key and do not disable certificate verification in the app.

For a temporary experiment on a trusted private network only, `PHOTO_ALLOW_INSECURE_LAN=1` permits HTTP with a non-loopback `PHOTO_HOST`. HTTP exposes both the token and photos to the network; this is not suitable for production or public internet access. Do not forward the port to the internet. The service provides a shared token, not individual user accounts or roles.

## API

Send `Authorization: Bearer <token>` on every `/api` request. JSON responses use `{ "error": { "code": "...", "message": "..." } }` for errors. Paths in responses are relative to the configured server address.

| Method and path | Purpose |
| --- | --- |
| `GET /health` | Basic server status; no token required. |
| `POST /api/photos` | Multipart upload: file field `photo`, optional text field `designId`. |
| `GET /api/photos?designId=ABC&categoryId=uncategorized&limit=30&offset=0` | List photos; optional `designId` is an exact match and `categoryId` is a category ID or `uncategorized`. Only direct members are shown. Limit is 1–100. |
| `GET /api/photos/{id}` | Photo metadata and relative image URLs. |
| `GET /api/photos/{id}/original` | Original uploaded bytes. |
| `GET /api/photos/{id}/thumbnail` | WebP thumbnail. |
| `PATCH /api/photos/{id}` | JSON `{ "designId": "ABC" }` to link/relink, or `null` to unlink. |
| `GET /api/categories` | List categories, each with an ID, name and nullable parent ID. |
| `POST /api/categories` | Create a category using `{ "name": "Earrings", "parentId": null }`. |
| `PUT /api/categories/{id}` | Rename or move a category using `name` and/or `parentId`; a null parent moves it to the top level. |
| `DELETE /api/categories/{id}` | Delete an empty category; photos and subcategories must first be moved. |
| `PUT /api/photos/{id}/category` | Assign or move a photo using `{ "categoryId": "..." }`; use null to remove its category. |
| `PUT /api/projects/{id}` | Save an editable photo project as multipart data: `operation` UUID, expected `revision` (0 for creation), `designId`, JSON `layers`, `edited`, and `original` on creation. The ID is a client-generated UUID. Reusing an operation ID with the same payload is safe; stale updates return 409. |
| `GET /api/projects/{id}/operations/{operation}` | Check a save ID: `committed` includes its revision and current project revision; `unknown` means no completed save is recorded. |
| `GET /api/photos/{id}/project` | Retrieve saved layers and revision for an editable photo. |
| `GET /api/photos/{id}/edited` | Retrieve the current edited image for an editable photo. The existing original endpoint returns the unchanged original. |
| `GET /api/designs/{design}/qr-codes` | List the default and custom QR values for a design. |
| `POST /api/designs/{design}/qr-codes` | Register a custom QR using `{ "code": "..." }`; the same registered value cannot belong to two designs. |
| `DELETE /api/designs/{design}/qr-codes` | Remove a custom QR using `{ "code": "..." }`; the default cannot be removed. Removing a value may affect printed labels. |
| `GET /api/qr/resolve?value=...` | Find possible designs for a QR, including known legacy values. Callers must ask the user if multiple designs match. |

Category tables are created automatically at server startup without changing existing photo records or files. Existing photos start uncategorized. Stop the server and back up the entire storage folder before updating; restart the updated server before using categories in the Android app.

Editable project tables are also created at startup. Existing separate photo uploads remain unchanged and do not acquire editable layers automatically. Project originals may be up to 30 MiB; edited images up to 12 MiB. Keep backups of the complete storage folder; a sudden shutdown may leave unused project files that must be investigated before cleanup.

On startup, existing photo Design IDs gain their default QR in the index. Existing editable QR overlays are preserved, and known old prefixes from saved layers are indexed as legacy codes. Codes printed from older standalone photos with an unknown prefix cannot always be inferred; the app asks for the Design ID when lookup cannot identify one. If a custom code conflicts with another design's default, resolve the custom code ownership before creating that design.

Editable saves record completed operation IDs in SQLite. The Android app retains the same save ID and exact pending snapshot until confirmed, so a retry can check whether it already succeeded. First-save attempts use unique storage directories; existing interrupted folders are preserved, not overwritten or deleted. Restart the updated server before using the updated app. Keep only one server process running for a storage folder. A backup and restore test are still required; recovery has not been verified for every hardware power-loss scenario.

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
