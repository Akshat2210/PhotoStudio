# Photo organization and inventory proposal

Status: discussion draft. The design and implementation plan require approval before code changes.

Current direction: Design IDs and QR values are separate again. Each Design ID has a `<Design ID>_default` QR and may have additional custom QR values. The inventory and quantity proposals below remain unimplemented and require separate decisions.

## Existing project

- The desktop server stores photos and thumbnails on disk and metadata in SQLite. A photo may have a text Design ID; several photos can have the same Design ID.
- The Android app supports local drafts, photo editing, price and QR overlays, uploads, and an HTTPS server gallery with exact Design ID search. Its Unlinked filter currently applies only to the current page.
- There are no server-side categories, independent design records, inventory quantities, or stock movements yet.
- The existing QR overlay contains an optional prefix followed by the Design ID. It identifies a design, not an individual stock record. Current scanning uses a camera photo, not a live viewfinder.
- The server uses a shared API token, so the system cannot reliably identify which individual employee made an inventory change.
- Existing tests cover server API behavior and Android components; real-device and end-to-end validation are still needed. The tests were reviewed, not run for this proposal.

## Nested photo categories

Example: Jewellery → Earrings → Jhumka → Bridal.

Recommend one category per photo for the first version, with photos allowed to remain uncategorized. A single category makes browsing, moving, and counting straightforward. Multiple categories would support overlapping classifications but add complexity; tags or multiple category assignments can be considered later.

Proposed Android gallery features:

- Browse a category tree with breadcrumbs and an option to include photos in subcategories.
- Create, rename, and move categories, with validation against category loops and confusing duplicate names.
- Search and filter by category and Design ID.
- Assign or move several selected photos at once, with a server-side Uncategorized view.
- Explain the effect of category operations. Initially allow deletion only of empty categories; moving or renaming categories must not move or delete photo files.

## Design IDs, QR codes, and quantities

The Design ID is the broad design. A design can have multiple photos and multiple QR inventory records. Each QR record represents a stock group and holds its quantity. **A design needs at least one QR inventory record to have any stock quantity.** A design without QR records has a total of zero. The exact physical meaning of a QR stock group still needs confirmation.

Example:

```text
Category: Jewellery → Earrings → Jhumka
    Photo A ──┐
    Photo B ──┴── Design D100
                      ├── QR Q1: 5 pieces
                      └── QR Q2: 3 pieces
                          Design total: 8 pieces
```

Photos can exist without a design or QR code. Design totals are calculated from the associated QR quantities. Each stock addition, removal, or correction should record the change, reason, and time. Keep identifiers as text so leading zeroes remain. The existing app trims surrounding spaces from Design IDs; preserve or explicitly agree on that behavior.

Use database transactions, unique QR values, nonnegative quantity checks, and request identifiers so concurrent actions and retried requests do not apply changes twice or corrupt totals. The shared token is insufficient for reliable employee-level attribution; individual credentials would be a later feature.

### Existing QR codes

Existing QR overlays may contain a Design ID alone or with a user-specified prefix. They identify a design, not a QR stock group. Preserve a legacy design lookup path; new inventory codes should use a distinguishable format after checking actual labels and scanners. If a value is ambiguous, show possible matches for the user to choose. Register an old code as an inventory QR only by an explicit, conflict-checked action; never silently reinterpret it.

## Scope

First version: nested categories, breadcrumbs, bulk photo assignment, correct Uncategorized filtering, designs and QR stock records, scanning or manual lookup, stock changes, design totals, and stock history. Preserve photo editing, existing uploads, HTTPS verification, and token protection.

Potential later features: live scanning, recent categories, low-stock alerts, printable labels, tags or multiple categories, individual user accounts, and linking original and edited uploads as versions of one work.

## Backup, upgrade, and verification

1. Agree on business rules and design before implementation. Create a versioned SQLite migration preserving existing photo IDs, Design IDs, and files. Existing photos start uncategorized; existing nonempty Design IDs can become design records without inventing stock quantities.
2. Stop the server and back up the entire storage folder, including database and images. Do not copy only the SQLite database while the server is running.
3. Test the migration on a copy, including missing and shared Design IDs and leading zeroes. Restore the backup to a separate test location and verify database records and photos.
4. Test category moves, loops, bulk assignment, QR conflicts, concurrent inventory changes, failed requests and retries, nonnegative stock, and existing photo/API workflows.
5. Test Android against a configured HTTPS server and then with the actual phone, network, printed labels, and scanner.

Initially the photo server would be the source of truth for inventory managed here. Do not change the accounting application, billing, or production database without an approved integration plan. Before integration, choose one authoritative stock system and specify how confirmed sales update it once without divergent counts.

## Open decisions

1. Does one QR represent a batch of identical pieces, and can more pieces be added to the same QR later?
2. How should stock leave the system initially: manual actions, future billing integration, or both? Which reasons should be available?
3. Are printed QR or barcode labels already in use, and do they encode Design IDs or individual stock groups?
4. Is one category per photo sufficient initially?
5. Agree on QR value generation, the scan format, conflict handling, and how existing code prefixes are recognized.

No APK should be produced unless specifically requested.
