# Photo Studio issues

Review of app and server at commit `bcffb2a`. Recovery changes for PHOTO-001 and PHOTO-002 are implemented in the working tree and need real-device interruption testing. The review did not exercise the workflow on physical phones or interrupt the production server.

## PHOTO-001 — First save can get stuck after a server interruption

**Priority:** High

**Status:** Recovery implemented; real interruption testing pending

The server creates the project photo directory before committing its database record. If the server stops in between, the folder can remain without a matching record. Retrying the first save uses the same photo ID and fails when the server attempts to create the existing folder.

An orphan folder was simulated with isolated test data; the server returned HTTP 500. A real process crash was not tested. See `server/src/app.js`, project creation and cleanup.

**Implemented:** New project attempts use separate unique directories and file names, so a retry does not overwrite or depend on an interrupted attempt's files. The database records the chosen directory and completed operation in the same transaction. Older orphan folders are left untouched. Interrupted attempts can leave unused files that need careful investigation before cleanup; backups remain necessary.

## PHOTO-002 — Multiple connection failures can prevent automatic save recovery

**Priority:** High

**Status:** Recovery implemented; real interruption testing pending

If a save commits but its response is lost, the app keeps the pending operation ID for reconciliation. A retry records a new pending ID before checking the old one. If the connection fails again during that check, the original ID may be lost. A later retry can report a conflict even though the original save succeeded. The local draft should remain available, but recovery may need manual comparison.

**Implemented:** The phone saves the operation ID and an exact image/settings snapshot before sending, and retains them across unconfirmed retries. The server stores completed operation IDs durably and exposes their status even after later saves. A confirmed older save does not automatically overwrite a newer server revision. Legacy pending saves without a snapshot may still need manual review. Test repeated disconnections on a phone before relying on this workflow.

## PHOTO-003 — Concurrent category and Design ID updates can overwrite each other

**Priority:** High

**Status:** Open

Editable photo saves use revision checks, but category assignments and direct Design ID updates do not require the client's expected version. If two devices update the same field, the later request can overwrite the earlier one without warning.

**Possible direction:** Add version checks for these updates and present a clear conflict message. Include simultaneous edits from two devices in testing.

## PHOTO-004 — No server-side edit history

**Priority:** Medium

**Status:** Open

After a successful project update, the current editable settings are replaced and the previous edited image is removed. The original is retained, but the earlier edited version cannot be restored from the server.

**Possible direction:** Consider a bounded version history and restore workflow, with explicit storage and retention rules.

## PHOTO-005 — Conflict recovery is difficult for users

**Priority:** Medium

**Status:** Open

A rejected stale save is reported as a general unconfirmed save. The app does not compare the local and server versions or offer a guided way to retain and reapply edits. Opening the server copy creates another local draft.

**Possible direction:** Explain the conflict clearly, preserve the local draft, show which version is newer, and offer a safe review or save-as-copy workflow.

## PHOTO-006 — Shared token and original-photo metadata

**Priority:** Medium

**Status:** Open

Anyone with the shared token has the same library access, and changes cannot be reliably attributed to an individual. Untouched originals can also contain camera metadata such as location.

**Possible direction:** Consider individual credentials and access controls. Make metadata handling clear when storing and sharing originals.

## Verification notes

The server's 13 automated tests passed, including a simultaneous editable-save test. Android unit tests passed and device tests compiled. Physical two-device tests, actual Wi-Fi interruptions, server crash testing, and restore testing remain outstanding. No APK was produced during the review.
