import test from 'node:test';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { createPhotoApp } from '../src/app.js';

test('existing photo database and files survive category setup and restart', async () => {
  const root = await mkdtemp(path.join(os.tmpdir(), 'gurukripa-category-upgrade-'));
  const id = 'a19a67a3-c42c-4090-bc88-c8d9e648ef80';
  let app;
  try {
    const db = new DatabaseSync(path.join(root, 'photos.sqlite'));
    db.exec(`CREATE TABLE photos (id TEXT PRIMARY KEY, design_id TEXT, created_at TEXT NOT NULL,
      width INTEGER NOT NULL, height INTEGER NOT NULL, original_bytes INTEGER NOT NULL,
      mime_type TEXT NOT NULL, extension TEXT NOT NULL);`);
    db.prepare('INSERT INTO photos VALUES (?,?,?,?,?,?,?,?)').run(id, '00017', '2026-01-01', 1, 1, 4, 'image/jpeg', 'jpg');
    db.exec(`CREATE TABLE photo_projects (photo_id TEXT PRIMARY KEY, revision INTEGER NOT NULL, layers TEXT NOT NULL, edited_file TEXT NOT NULL, thumbnail_file TEXT NOT NULL, last_operation TEXT NOT NULL, operation_hash TEXT NOT NULL)`);
    db.prepare('INSERT INTO photo_projects VALUES (?,?,?,?,?,?,?)').run(id, 1, JSON.stringify({design:'00017',showQr:true,qrPrefix:'ID:'}), 'edited.jpg', 'thumb.webp', 'old-operation', 'old-hash');
    db.close();
    const photoDir = path.join(root, 'photos', id);
    await mkdir(photoDir, { recursive: true });
    await writeFile(path.join(photoDir, 'original.jpg'), 'test');
    app = await createPhotoApp({ storageDir: root, token: 'test-token-0123456789-abcdefghijklmnopqrstuvwxyz' });
    app.close(); app = null;
    app = await createPhotoApp({ storageDir: root, token: 'test-token-0123456789-abcdefghijklmnopqrstuvwxyz' });
    const check = new DatabaseSync(path.join(root, 'photos.sqlite'));
    assert.equal(check.prepare('SELECT design_id FROM photos WHERE id=?').get(id).design_id, '00017');
    assert.equal(check.prepare('SELECT COUNT(*) AS count FROM photo_categories').get().count, 0);
    assert.equal(check.prepare('SELECT design_id FROM design_qr_codes WHERE code=?').get('00017_default').design_id, '00017');
    assert.equal(check.prepare('SELECT design_id FROM legacy_qr_aliases WHERE code=?').get('ID:00017').design_id, '00017');
    assert.equal(JSON.parse(check.prepare('SELECT layers FROM photo_projects WHERE photo_id=?').get(id).layers).qrPrefix, 'ID:');
    check.close();
    assert.equal((await readFile(path.join(photoDir, 'original.jpg'))).toString(), 'test');
  } finally {
    if (app) app.close();
    if (path.dirname(root) === path.resolve(os.tmpdir()) && path.basename(root).startsWith('gurukripa-category-upgrade-')) {
      await rm(root, { recursive: true, force: true });
    }
  }
});
