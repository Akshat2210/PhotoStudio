import express from 'express';
import multer from 'multer';
import sharp from 'sharp';
import { DatabaseSync } from 'node:sqlite';
import { createHash, randomUUID, timingSafeEqual } from 'node:crypto';
import { mkdir, writeFile, rm } from 'node:fs/promises';
import path from 'node:path';

const MAX_FILE_BYTES = 12 * 1024 * 1024;
const MAX_PIXELS = 40_000_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const FORMAT = { jpeg: ['jpg', 'image/jpeg'], png: ['png', 'image/png'], webp: ['webp', 'image/webp'] };

class ApiError extends Error {
  constructor(status, code, message) { super(message); this.status = status; this.code = code; }
}

function publicPhoto(row) {
  return {
    id: row.id, designId: row.design_id, createdAt: row.created_at,
    width: row.width, height: row.height, originalBytes: row.original_bytes,
    mimeType: row.mime_type,
    originalUrl: `/api/photos/${row.id}/original`,
    thumbnailUrl: `/api/photos/${row.id}/thumbnail`,
  };
}

function textDesignId(value) {
  if (value === undefined || value === null || value === '') return null;
  if (typeof value !== 'string') throw new ApiError(400, 'INVALID_DESIGN_ID', 'designId must be text.');
  const result = value.trim();
  if (!result) return null;
  if ([...result].length > 50 || /[\x00-\x1f\x7f]/.test(result)) {
    throw new ApiError(400, 'INVALID_DESIGN_ID', 'designId must be at most 50 characters without control characters.');
  }
  return result;
}

function numberParam(value, fallback, maximum) {
  if (value === undefined) return fallback;
  if (typeof value !== 'string' || !/^\d+$/.test(value)) throw new ApiError(400, 'INVALID_PAGINATION', 'Pagination values must be whole numbers.');
  const number = Number(value);
  if (!Number.isSafeInteger(number) || number > maximum) throw new ApiError(400, 'INVALID_PAGINATION', 'Pagination value is out of range.');
  return number;
}

export async function createPhotoApp({ storageDir, token, requireDevice = true }) {
  if (typeof token !== 'string' || Buffer.byteLength(token, 'utf8') < 32 || /[^\x21-\x7e]/.test(token)) {
    throw new Error('PHOTO_API_TOKEN must be at least 32 bytes of visible ASCII, with no spaces.');
  }
  if (!storageDir || !path.isAbsolute(storageDir)) throw new Error('storageDir must be an absolute path.');
  const root = path.resolve(storageDir);
  const imagesDir = path.join(root, 'photos');
  await mkdir(imagesDir, { recursive: true });
  const db = new DatabaseSync(path.join(root, 'photos.sqlite'));
  db.exec(`PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON;
    CREATE TABLE IF NOT EXISTS photos (
      id TEXT PRIMARY KEY, design_id TEXT, created_at TEXT NOT NULL,
      width INTEGER NOT NULL, height INTEGER NOT NULL, original_bytes INTEGER NOT NULL,
      mime_type TEXT NOT NULL, extension TEXT NOT NULL
    );
    CREATE INDEX IF NOT EXISTS idx_photos_design_created ON photos (design_id, created_at DESC, id DESC);
    CREATE TABLE IF NOT EXISTS categories (
      id TEXT PRIMARY KEY, parent_id TEXT REFERENCES categories(id) ON DELETE RESTRICT,
      name TEXT NOT NULL
    );
    CREATE UNIQUE INDEX IF NOT EXISTS categories_sibling_name ON categories (coalesce(parent_id, ''), name COLLATE NOCASE);
    CREATE TABLE IF NOT EXISTS photo_categories (
      photo_id TEXT PRIMARY KEY REFERENCES photos(id) ON DELETE CASCADE,
      category_id TEXT NOT NULL REFERENCES categories(id) ON DELETE RESTRICT
    );
    CREATE INDEX IF NOT EXISTS photo_categories_category ON photo_categories(category_id);
    CREATE TABLE IF NOT EXISTS photo_projects (
      photo_id TEXT PRIMARY KEY REFERENCES photos(id) ON DELETE RESTRICT,
      revision INTEGER NOT NULL, layers TEXT NOT NULL, edited_file TEXT NOT NULL,
      thumbnail_file TEXT NOT NULL, last_operation TEXT NOT NULL, operation_hash TEXT NOT NULL
    );
    CREATE TABLE IF NOT EXISTS photo_project_operations (
      operation_id TEXT PRIMARY KEY, photo_id TEXT NOT NULL REFERENCES photos(id),
      operation_hash TEXT NOT NULL, revision INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS photo_project_storage (
      photo_id TEXT PRIMARY KEY REFERENCES photos(id), directory_name TEXT NOT NULL UNIQUE
    );
    CREATE TABLE IF NOT EXISTS designs (id TEXT PRIMARY KEY);
    CREATE TABLE IF NOT EXISTS design_qr_codes (
      code TEXT PRIMARY KEY, design_id TEXT NOT NULL REFERENCES designs(id),
      is_default INTEGER NOT NULL CHECK(is_default IN (0,1))
    );
    CREATE UNIQUE INDEX IF NOT EXISTS design_one_default_qr ON design_qr_codes(design_id) WHERE is_default=1;
    CREATE TABLE IF NOT EXISTS legacy_qr_aliases (
      code TEXT NOT NULL, design_id TEXT NOT NULL, PRIMARY KEY(code, design_id)
    );
    CREATE TABLE IF NOT EXISTS device_certificates (
      fingerprint TEXT PRIMARY KEY, public_key_hash TEXT NOT NULL,
      name TEXT NOT NULL, registered_at TEXT NOT NULL, revoked_at TEXT
    );`);
  db.exec('CREATE UNIQUE INDEX IF NOT EXISTS device_active_public_key ON device_certificates(public_key_hash) WHERE revoked_at IS NULL');
  const insert = db.prepare('INSERT INTO photos (id,design_id,created_at,width,height,original_bytes,mime_type,extension) VALUES (?,?,?,?,?,?,?,?)');
  const find = db.prepare('SELECT * FROM photos WHERE id=?');
  const setDesign = db.prepare('UPDATE photos SET design_id=? WHERE id=?');
  const listAll = db.prepare('SELECT * FROM photos ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?');
  const listDesign = db.prepare('SELECT * FROM photos WHERE design_id=? ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?');
  function ensureDesign(id) {
    if (id === null) return;
    const defaultCode = `${id}_default`;
    const owner = db.prepare('SELECT design_id FROM design_qr_codes WHERE code=?').get(defaultCode);
    if (owner && owner.design_id !== id) throw new ApiError(409, 'QR_CODE_CONFLICT', 'The default QR code already belongs to another design.');
    db.prepare('INSERT OR IGNORE INTO designs(id) VALUES (?)').run(id);
    db.prepare('INSERT OR IGNORE INTO design_qr_codes(code,design_id,is_default) VALUES (?,?,1)').run(defaultCode,id);
  }
  db.exec('BEGIN IMMEDIATE');
  try {
    for (const row of db.prepare('SELECT DISTINCT design_id FROM photos WHERE design_id IS NOT NULL').all()) ensureDesign(row.design_id);
    for (const row of db.prepare('SELECT layers FROM photo_projects').all()) {
      let data; try { data = JSON.parse(row.layers); } catch { continue; }
      if (data && data.showQr && !Object.hasOwn(data,'qrValue') && typeof data.design === 'string' && data.design.trim()) {
        let id; try { id = textDesignId(data.design); } catch { continue; }
        const prefix = typeof data.qrPrefix === 'string' ? data.qrPrefix : '';
        db.prepare('INSERT OR IGNORE INTO legacy_qr_aliases(code,design_id) VALUES (?,?)').run(prefix + id,id);
      }
    }
    db.exec('COMMIT');
  } catch (error) { db.exec('ROLLBACK'); db.close(); throw error; }

  const app = express();
  app.disable('x-powered-by');
  app.use((req, res, next) => {
    res.set('X-Content-Type-Options', 'nosniff');
    res.set('Cache-Control', 'private, no-store');
    next();
  });
  app.get('/health', (_req, res) => res.json({ status: 'ok' }));
  const expected = Buffer.from(token, 'utf8');
  app.use('/api', (req, res, next) => {
    const header = req.get('authorization') || '';
    const supplied = Buffer.from(header.startsWith('Bearer ') ? header.slice(7) : '', 'utf8');
    if (supplied.length !== expected.length || !timingSafeEqual(supplied, expected)) {
      res.set('WWW-Authenticate', 'Bearer');
      return res.status(401).json({ error: { code: 'UNAUTHORIZED', message: 'A valid API token is required.' } });
    }
    if (requireDevice) {
      let peer;
      try { peer = req.socket.encrypted && req.socket.authorized ? req.socket.getPeerCertificate() : null; } catch { peer = null; }
      if (!peer?.raw?.length) return res.status(403).json({ error: { code: 'DEVICE_CERTIFICATE_REQUIRED', message: 'A registered device certificate is required.' } });
      const fingerprint = createHash('sha256').update(peer.raw).digest('hex');
      const device = db.prepare('SELECT name FROM device_certificates WHERE fingerprint=? AND revoked_at IS NULL').get(fingerprint);
      if (!device) return res.status(403).json({ error: { code: 'DEVICE_NOT_REGISTERED', message: 'This device certificate is not registered or has been revoked.' } });
      req.device = { fingerprint, name: device.name };
      console.log(`Device request: ${device.name} ${req.method}`);
    }
    next();
  });
  app.get('/api/device', (req, res) => {
    if (!req.device) return res.status(403).json({ error: { code: 'DEVICE_CERTIFICATE_REQUIRED', message: 'A registered device certificate is required.' } });
    res.json({ device: req.device });
  });

  const findCategory = db.prepare('SELECT id, parent_id AS parentId, name FROM categories WHERE id=?');
  function category(id) {
    if (typeof id !== 'string' || !UUID.test(id)) throw new ApiError(404, 'CATEGORY_NOT_FOUND', 'Category not found.');
    const result = findCategory.get(id.toLowerCase());
    if (!result) throw new ApiError(404, 'CATEGORY_NOT_FOUND', 'Category not found.');
    return result;
  }
  function categoryName(value) {
    if (typeof value !== 'string' || !value.trim() || [...value.trim()].length > 80 || /[\x00-\x1f\x7f]/.test(value)) {
      throw new ApiError(400, 'INVALID_CATEGORY_NAME', 'Category name must be 1 to 80 characters without control characters.');
    }
    return value.trim();
  }
  function uniqueCategory(name, parentId, exceptId = '') {
    if (db.prepare("SELECT id FROM categories WHERE parent_id IS ? AND name = ? COLLATE NOCASE AND id <> ?").get(parentId, name, exceptId)) {
      throw new ApiError(409, 'DUPLICATE_CATEGORY', 'A category with this name already exists here.');
    }
  }
  const json = express.json({ limit: '8kb', strict: true });
  function qrCode(value) {
    if (typeof value !== 'string' || !value.trim() || [...value].length > 160 || /[\x00-\x1f\x7f]/.test(value)) throw new ApiError(400, 'INVALID_QR_CODE', 'QR code must be 1 to 160 characters without control characters.');
    return value;
  }
  function registerQr(id, value) {
    const code = qrCode(value); ensureDesign(id);
    const owner = db.prepare('SELECT design_id,is_default FROM design_qr_codes WHERE code=?').get(code);
    if (owner && owner.design_id !== id) throw new ApiError(409, 'QR_CODE_CONFLICT', 'This QR code already belongs to another design.');
    if (!owner) db.prepare('INSERT INTO design_qr_codes(code,design_id,is_default) VALUES (?,?,0)').run(code,id);
    return { code, isDefault: Boolean(owner?.is_default) };
  }
  app.get('/api/designs/:design/qr-codes', (req, res) => {
    const id = textDesignId(req.params.design);
    if (!id) throw new ApiError(400, 'INVALID_DESIGN_ID', 'Design ID is required.');
    const codes = db.prepare('SELECT code,is_default AS isDefault FROM design_qr_codes WHERE design_id=? ORDER BY is_default DESC,code').all(id);
    if (!codes.length) {
      const owner = db.prepare('SELECT design_id FROM design_qr_codes WHERE code=?').get(`${id}_default`);
      if (owner && owner.design_id !== id) throw new ApiError(409, 'QR_CODE_CONFLICT', 'The default QR code already belongs to another design.');
      codes.push({ code: `${id}_default`, isDefault: 1 });
    }
    res.json({ designId: id, codes });
  });
  app.post('/api/designs/:design/qr-codes', json, (req, res) => {
    const id = textDesignId(req.params.design);
    if (!id || !req.body || Object.keys(req.body).length !== 1 || !Object.hasOwn(req.body,'code')) throw new ApiError(400, 'INVALID_FIELD', 'Provide a Design ID and QR code.');
    const code = qrCode(req.body.code);
    db.exec('BEGIN IMMEDIATE');
    try {
      const existed = db.prepare('SELECT 1 FROM design_qr_codes WHERE code=?').get(code);
      const result = registerQr(id,code);
      db.exec('COMMIT');
      res.status(existed ? 200 : 201).json({ designId: id, ...result });
    } catch (error) { db.exec('ROLLBACK'); throw error; }
  });
  app.delete('/api/designs/:design/qr-codes', json, (req, res) => {
    const id = textDesignId(req.params.design);
    if (!id || !req.body || Object.keys(req.body).length !== 1 || !Object.hasOwn(req.body,'code')) throw new ApiError(400, 'INVALID_FIELD', 'Provide a Design ID and QR code.');
    const code = qrCode(req.body.code), record = db.prepare('SELECT is_default FROM design_qr_codes WHERE design_id=? AND code=?').get(id,code);
    if (!record) throw new ApiError(404, 'QR_CODE_NOT_FOUND', 'QR code not found for this design.');
    if (record.is_default) throw new ApiError(409, 'DEFAULT_QR_REQUIRED', 'A default QR code cannot be removed.');
    db.prepare('DELETE FROM design_qr_codes WHERE design_id=? AND code=?').run(id,code);
    res.status(204).end();
  });
  app.get('/api/qr/resolve', (req, res) => {
    const code = qrCode(req.query.value);
    const matches = new Map();
    for (const row of db.prepare('SELECT design_id FROM design_qr_codes WHERE code=?').all(code)) matches.set(row.design_id,'registered');
    for (const row of db.prepare('SELECT id AS design_id FROM designs WHERE id=?').all(code)) if(!matches.has(row.design_id))matches.set(row.design_id,'legacy');
    for (const row of db.prepare('SELECT design_id FROM legacy_qr_aliases WHERE code=?').all(code)) if(!matches.has(row.design_id))matches.set(row.design_id,'legacy');
    res.json({ code, matches: [...matches].map(([designId,source]) => ({ designId,source })) });
  });
  app.get('/api/categories', (_req, res) => {
    res.json({ categories: db.prepare('SELECT id, parent_id AS parentId, name FROM categories ORDER BY name COLLATE NOCASE, id').all() });
  });
  app.post('/api/categories', json, (req, res) => {
    if (!req.body || Object.keys(req.body).some(k => !['name', 'parentId'].includes(k))) throw new ApiError(400, 'INVALID_FIELD', 'Provide a name and optional parentId.');
    const name = categoryName(req.body.name);
    const parentId = req.body.parentId == null ? null : category(req.body.parentId).id;
    uniqueCategory(name, parentId);
    const id = randomUUID();
    db.prepare('INSERT INTO categories(id,parent_id,name) VALUES (?,?,?)').run(id, parentId, name);
    res.status(201).json({ category: findCategory.get(id) });
  });
  app.put('/api/categories/:id', json, (req, res) => {
    const current = category(req.params.id);
    if (!req.body || !Object.keys(req.body).length || Object.keys(req.body).some(k => !['name', 'parentId'].includes(k))) throw new ApiError(400, 'INVALID_FIELD', 'Provide name or parentId.');
    const name = Object.hasOwn(req.body, 'name') ? categoryName(req.body.name) : current.name;
    const parentId = Object.hasOwn(req.body, 'parentId') ? (req.body.parentId === null ? null : category(req.body.parentId).id) : current.parentId;
    let ancestor = parentId;
    while (ancestor !== null) {
      if (ancestor === current.id) throw new ApiError(409, 'CATEGORY_CYCLE', 'A category cannot be moved inside itself.');
      ancestor = category(ancestor).parentId;
    }
    uniqueCategory(name, parentId, current.id);
    db.prepare('UPDATE categories SET name=?,parent_id=? WHERE id=?').run(name, parentId, current.id);
    res.json({ category: findCategory.get(current.id) });
  });
  app.delete('/api/categories/:id', (req, res) => {
    const current = category(req.params.id);
    if (db.prepare('SELECT 1 FROM categories WHERE parent_id=? LIMIT 1').get(current.id) || db.prepare('SELECT 1 FROM photo_categories WHERE category_id=? LIMIT 1').get(current.id)) {
      throw new ApiError(409, 'CATEGORY_NOT_EMPTY', 'Move its photos and subcategories before deleting this category.');
    }
    db.prepare('DELETE FROM categories WHERE id=?').run(current.id);
    res.status(204).end();
  });

  const upload = multer({ storage: multer.memoryStorage(), limits: {
    fileSize: MAX_FILE_BYTES, files: 1, fields: 1, parts: 2, fieldSize: 256, fieldNameSize: 32,
  } });
  let uploadsInProgress = 0;
  app.post('/api/photos', (req, res, next) => {
    if (uploadsInProgress >= 3) return next(new ApiError(503, 'BUSY', 'Too many uploads; try again shortly.'));
    uploadsInProgress++;
    let released = false;
    const release = () => { if (!released) { released = true; uploadsInProgress--; } };
    res.once('finish', release); res.once('close', release);
    next();
  }, upload.single('photo'), async (req, res) => {
    const designId = textDesignId(req.body?.designId);
    if (Object.keys(req.body || {}).some(key => key !== 'designId')) throw new ApiError(400, 'INVALID_FIELD', 'Only the designId field is supported.');
    if (!req.file || !req.file.buffer.length) throw new ApiError(400, 'PHOTO_REQUIRED', 'Attach one image in the photo field.');
    let metadata, thumbnail;
    try {
      const image = sharp(req.file.buffer, { limitInputPixels: MAX_PIXELS, failOn: 'warning' });
      metadata = await image.metadata();
      if (!FORMAT[metadata.format] || !metadata.width || !metadata.height || (metadata.pages || 1) !== 1) {
        throw new ApiError(415, 'UNSUPPORTED_IMAGE', 'Upload a single JPEG, PNG or WebP image.');
      }
      thumbnail = await image.rotate().resize({ width: 480, height: 480, fit: 'inside', withoutEnlargement: true }).webp({ quality: 78 }).toBuffer();
    } catch (error) {
      if (error instanceof ApiError) throw error;
      throw new ApiError(415, 'INVALID_IMAGE', 'The image is invalid, unsupported, or exceeds the pixel limit.');
    }
    const id = randomUUID();
    const [extension, mimeType] = FORMAT[metadata.format];
    const dir = path.join(imagesDir, id);
    await mkdir(dir);
    try {
      await writeFile(path.join(dir, `original.${extension}`), req.file.buffer, { flag: 'wx' });
      await writeFile(path.join(dir, 'thumbnail.webp'), thumbnail, { flag: 'wx' });
      db.exec('BEGIN IMMEDIATE');
      try { ensureDesign(designId); insert.run(id, designId, new Date().toISOString(), metadata.width, metadata.height, req.file.size, mimeType, extension); db.exec('COMMIT'); }
      catch (error) { db.exec('ROLLBACK'); throw error; }
    } catch (error) {
      try { await rm(dir, { recursive: true, force: true }); } catch (cleanupError) { console.error('Could not remove incomplete upload:', cleanupError.message); }
      throw error;
    }
    res.status(201).location(`/api/photos/${id}`).json({ photo: publicPhoto(find.get(id)) });
  });

  app.get('/api/photos', (req, res) => {
    const limit = numberParam(req.query.limit, 30, 100);
    const offset = numberParam(req.query.offset, 0, 1_000_000);
    if (limit < 1) throw new ApiError(400, 'INVALID_PAGINATION', 'limit must be between 1 and 100.');
    const designId = textDesignId(req.query.designId);
    const categoryId = req.query.categoryId;
    let rows;
    if (categoryId === undefined) rows = designId === null ? listAll.all(limit, offset) : listDesign.all(designId, limit, offset);
    else {
      const selected = categoryId === 'uncategorized' ? null : category(categoryId).id;
      rows = db.prepare(`SELECT p.* FROM photos p LEFT JOIN photo_categories pc ON pc.photo_id=p.id
        WHERE pc.category_id IS ? AND (? IS NULL OR p.design_id=?) ORDER BY p.created_at DESC,p.id DESC LIMIT ? OFFSET ?`).all(selected, designId, designId, limit, offset);
    }
    res.json({ photos: rows.map(publicPhoto), limit, offset });
  });
  function getPhoto(req) {
    if (!UUID.test(req.params.id)) throw new ApiError(404, 'NOT_FOUND', 'Photo not found.');
    const row = find.get(req.params.id.toLowerCase());
    if (!row) throw new ApiError(404, 'NOT_FOUND', 'Photo not found.');
    return row;
  }
  const projectUpload = multer({ storage: multer.memoryStorage(), limits: { fileSize: 30 * 1024 * 1024, files: 2, fields: 4, parts: 6, fieldSize: 256 * 1024 } });
  const findProject = db.prepare('SELECT * FROM photo_projects WHERE photo_id=?');
  const findOperation = db.prepare('SELECT * FROM photo_project_operations WHERE operation_id=?');
  const findStorage = db.prepare('SELECT directory_name FROM photo_project_storage WHERE photo_id=?');
  const photoDir = id => path.join(imagesDir, findStorage.get(id)?.directory_name || id);
  const activeProjectSaves = new Set();
  app.get('/api/projects/:id/operations/:operation', (req, res) => {
    const id = req.params.id.toLowerCase(), operation = req.params.operation.toLowerCase();
    if (!UUID.test(id) || !UUID.test(operation)) throw new ApiError(404, 'OPERATION_NOT_FOUND', 'Save operation not found.');
    const record = findOperation.get(operation), project = findProject.get(id);
    if (record && record.photo_id === id) return res.json({ status: 'committed', revision: record.revision, currentRevision: project.revision });
    if (!record && project?.last_operation === operation && /^[a-f0-9]{64}$/.test(project.operation_hash)) return res.json({ status: 'committed', revision: project.revision, currentRevision: project.revision });
    res.json({ status: 'unknown' });
  });
  app.get('/api/photos/:id/project', (req, res) => {
    const photo = getPhoto(req), project = findProject.get(photo.id);
    if (!project) throw new ApiError(404, 'NO_PROJECT', 'This photo has no editable layers.');
    res.json({ photo: publicPhoto(photo), revision: project.revision, layers: JSON.parse(project.layers), lastOperation: project.last_operation });
  });
  app.put('/api/projects/:id', (req, res, next) => {
    if (uploadsInProgress >= 3) return next(new ApiError(503, 'BUSY', 'Too many uploads; try again shortly.'));
    uploadsInProgress++; let released = false;
    const release = () => { if (!released) { released = true; uploadsInProgress--; } };
    res.once('finish', release); res.once('close', release); next();
  }, projectUpload.fields([{ name: 'original', maxCount: 1 }, { name: 'edited', maxCount: 1 }]), async (req, res) => {
    const id = req.params.id.toLowerCase();
    if (!UUID.test(id)) throw new ApiError(400, 'INVALID_PROJECT', 'Invalid project ID.');
    if (activeProjectSaves.has(id)) throw new ApiError(409, 'SAVE_IN_PROGRESS', 'A save for this photo is still in progress. Try again shortly.');
    activeProjectSaves.add(id);
    try {
    if (Object.keys(req.body).some(key => !['layers', 'designId', 'revision', 'operation'].includes(key))) throw new ApiError(400, 'INVALID_FIELD', 'Invalid project field.');
    const operation = typeof req.body.operation === 'string' ? req.body.operation.toLowerCase() : req.body.operation;
    if (typeof operation !== 'string' || !UUID.test(operation)) throw new ApiError(400, 'INVALID_OPERATION', 'Invalid operation ID.');
    if (!/^\d+$/.test(req.body.revision || '') || !Number.isSafeInteger(Number(req.body.revision))) throw new ApiError(400, 'INVALID_REVISION', 'Invalid revision.');
    const revision = Number(req.body.revision), designId = textDesignId(req.body.designId);
    let layers;
    try { layers = JSON.parse(req.body.layers); } catch { throw new ApiError(400, 'INVALID_LAYERS', 'Invalid layer settings.'); }
    if (!layers || typeof layers !== 'object' || Array.isArray(layers)) throw new ApiError(400, 'INVALID_LAYERS', 'Layer settings must be an object.');
    const edited = req.files?.edited?.[0], original = req.files?.original?.[0];
    if (!edited || edited.size > MAX_FILE_BYTES || (revision === 0 && !original)) throw new ApiError(400, 'INVALID_PROJECT_FILES', 'An edited image and an original for new projects are required.');
    const operationHash = createHash('sha256').update(JSON.stringify([revision, designId, layers])).update(edited.buffer).update(original?.buffer || Buffer.alloc(0)).digest('hex');
    const existing = findProject.get(id);
    const completed = findOperation.get(operation);
    if (completed) {
      if (completed.photo_id !== id || completed.operation_hash !== operationHash) throw new ApiError(409, 'OPERATION_CONFLICT', 'This operation ID was used for different content.');
      return res.json({ photo: publicPhoto(find.get(id)), revision: completed.revision, currentRevision: existing.revision });
    }
    if (existing?.last_operation === operation) {
      if (existing.operation_hash !== operationHash) throw new ApiError(409, 'OPERATION_CONFLICT', 'This operation ID was used for different content.');
      return res.json({ photo: publicPhoto(find.get(id)), revision: existing.revision });
    }
    if ((existing?.revision || 0) !== revision || (!existing && find.get(id))) throw new ApiError(409, 'REVISION_CONFLICT', 'The server photo changed. Open it again before saving.');
    if (existing && original) throw new ApiError(400, 'ORIGINAL_IMMUTABLE', 'The original cannot be replaced.');
    let meta, editedThumb, originalMeta;
    try {
      const image = sharp(edited.buffer, { limitInputPixels: MAX_PIXELS, failOn: 'warning' });
      meta = await image.metadata();
      if (!FORMAT[meta.format] || !meta.width || !meta.height || (meta.pages || 1) !== 1) throw new Error('Invalid edited image');
      editedThumb = await image.rotate().resize({ width: 480, height: 480, fit: 'inside', withoutEnlargement: true }).webp({ quality: 78 }).toBuffer();
      if (original) {
        originalMeta = await sharp(original.buffer, { limitInputPixels: MAX_PIXELS, failOn: 'warning' }).metadata();
        if (!FORMAT[originalMeta.format] || !originalMeta.width || !originalMeta.height || (originalMeta.pages || 1) !== 1) throw new Error('Invalid original image');
        await sharp(original.buffer, { limitInputPixels: MAX_PIXELS, failOn: 'warning' }).stats();
      }
    } catch { throw new ApiError(415, 'INVALID_IMAGE', 'Project images must be valid single JPEG, PNG or WebP images.'); }
    const directoryName = existing ? null : `project-${id}-${randomUUID()}`;
    const dir = existing ? photoDir(id) : path.join(imagesDir, directoryName), next = revision + 1;
    const attempt = randomUUID();
    const editedFile = `edited-${operation}-${attempt}.${FORMAT[meta.format][0]}`, thumbFile = `thumb-${operation}-${attempt}.webp`;
    let madeDir = false, saved = false, wroteEdited = false, wroteThumb = false;
    try {
      if (!existing) {
        await mkdir(dir);
        madeDir = true; await writeFile(path.join(dir, `original.${FORMAT[originalMeta.format][0]}`), original.buffer, { flag: 'wx', flush: true });
      }
      await writeFile(path.join(dir, editedFile), edited.buffer, { flag: 'wx', flush: true });
      wroteEdited = true;
      await writeFile(path.join(dir, thumbFile), editedThumb, { flag: 'wx', flush: true });
      wroteThumb = true;
      db.exec('BEGIN IMMEDIATE');
      try {
        const current = findProject.get(id);
        if ((current?.revision || 0) !== revision) throw new ApiError(409, 'REVISION_CONFLICT', 'The server photo changed. Open it again before saving.');
        if (!existing) {
          ensureDesign(designId);
          if (layers.showQr && Object.hasOwn(layers, 'qrValue')) {
            if (!designId || layers.qrDesign !== designId) throw new ApiError(400, 'INVALID_QR_DESIGN', 'Choose a QR for this design before saving.');
            registerQr(designId, layers.qrValue);
          }
          if (layers.showQr && !Object.hasOwn(layers,'qrValue') && typeof layers.design === 'string' && layers.design.trim()) db.prepare('INSERT OR IGNORE INTO legacy_qr_aliases(code,design_id) VALUES (?,?)').run((typeof layers.qrPrefix === 'string' ? layers.qrPrefix : '') + textDesignId(layers.design),textDesignId(layers.design));
          insert.run(id, designId, new Date().toISOString(), originalMeta.width, originalMeta.height, original.size, FORMAT[originalMeta.format][1], FORMAT[originalMeta.format][0]);
          db.prepare('INSERT INTO photo_project_storage(photo_id,directory_name) VALUES (?,?)').run(id, directoryName);
          db.prepare('INSERT INTO photo_projects VALUES (?,?,?,?,?,?,?)').run(id, next, JSON.stringify(layers), editedFile, thumbFile, operation, operationHash);
        } else {
          ensureDesign(designId);
          if (layers.showQr && Object.hasOwn(layers, 'qrValue')) {
            if (!designId || layers.qrDesign !== designId) throw new ApiError(400, 'INVALID_QR_DESIGN', 'Choose a QR for this design before saving.');
            registerQr(designId, layers.qrValue);
          }
          if (layers.showQr && !Object.hasOwn(layers,'qrValue') && typeof layers.design === 'string' && layers.design.trim()) db.prepare('INSERT OR IGNORE INTO legacy_qr_aliases(code,design_id) VALUES (?,?)').run((typeof layers.qrPrefix === 'string' ? layers.qrPrefix : '') + textDesignId(layers.design),textDesignId(layers.design));
          db.prepare('UPDATE photos SET design_id=? WHERE id=?').run(designId, id);
          db.prepare('UPDATE photo_projects SET revision=?,layers=?,edited_file=?,thumbnail_file=?,last_operation=?,operation_hash=? WHERE photo_id=?').run(next, JSON.stringify(layers), editedFile, thumbFile, operation, operationHash, id);
        }
        db.prepare('INSERT INTO photo_project_operations(operation_id,photo_id,operation_hash,revision) VALUES (?,?,?,?)').run(operation, id, operationHash, next);
        db.exec('COMMIT'); saved = true;
      } catch (error) { db.exec('ROLLBACK'); throw error; }
    } finally {
      if (!saved) {
        if (madeDir) await rm(dir, { recursive: true, force: true });
        else { if (wroteEdited) await rm(path.join(dir, editedFile), { force: true }); if (wroteThumb) await rm(path.join(dir, thumbFile), { force: true }); }
      }
    }
    if (existing) {
      await rm(path.join(dir, existing.edited_file), { force: true }).catch(() => {});
      await rm(path.join(dir, existing.thumbnail_file), { force: true }).catch(() => {});
    }
    res.status(existing ? 200 : 201).json({ photo: publicPhoto(find.get(id)), revision: next });
    } finally { activeProjectSaves.delete(id); }
  });
  app.get('/api/photos/:id', (req, res) => res.json({ photo: publicPhoto(getPhoto(req)) }));
  app.put('/api/photos/:id/category', json, (req, res) => {
    const photo = getPhoto(req);
    if (!req.body || !Object.hasOwn(req.body, 'categoryId') || Object.keys(req.body).length !== 1) throw new ApiError(400, 'INVALID_FIELD', 'Provide categoryId or null.');
    if (req.body.categoryId === null) db.prepare('DELETE FROM photo_categories WHERE photo_id=?').run(photo.id);
    else {
      const selected = category(req.body.categoryId);
      db.prepare('INSERT INTO photo_categories(photo_id,category_id) VALUES (?,?) ON CONFLICT(photo_id) DO UPDATE SET category_id=excluded.category_id').run(photo.id, selected.id);
    }
    res.json({ photo: publicPhoto(photo), categoryId: req.body.categoryId });
  });
  app.patch('/api/photos/:id', express.json({ limit: '2kb', strict: true }), (req, res) => {
    const row = getPhoto(req);
    if (!req.body || !Object.hasOwn(req.body, 'designId') || Object.keys(req.body).some(key => key !== 'designId')) {
      throw new ApiError(400, 'INVALID_FIELD', 'Provide only the designId field.');
    }
    const designId = textDesignId(req.body.designId);
    db.exec('BEGIN IMMEDIATE');
    try {
      ensureDesign(designId);
      setDesign.run(designId, row.id);
      if (findProject.get(row.id) && designId !== row.design_id) db.prepare('UPDATE photo_projects SET revision=revision+1,last_operation=?,operation_hash=? WHERE photo_id=?').run(randomUUID(), '', row.id);
      db.exec('COMMIT');
    } catch (error) { db.exec('ROLLBACK'); throw error; }
    res.json({ photo: publicPhoto(find.get(row.id)) });
  });
  app.get('/api/photos/:id/original', (req, res, next) => {
    const row = getPhoto(req);
    res.type(row.mime_type).sendFile(path.join(photoDir(row.id), `original.${row.extension}`), error => {
      if (error && !res.headersSent) next(new ApiError(404, 'FILE_UNAVAILABLE', 'The original photo is unavailable.'));
    });
  });
  app.get('/api/photos/:id/thumbnail', (req, res, next) => {
    const row = getPhoto(req);
    const project = findProject.get(row.id);
    res.type('image/webp').sendFile(path.join(photoDir(row.id), project ? project.thumbnail_file : 'thumbnail.webp'), error => {
      if (error && !res.headersSent) next(new ApiError(404, 'FILE_UNAVAILABLE', 'The thumbnail is unavailable.'));
    });
  });
  app.get('/api/photos/:id/edited', (req, res, next) => {
    const row = getPhoto(req), project = findProject.get(row.id);
    if (!project) throw new ApiError(404, 'NO_PROJECT', 'This photo has no edited copy.');
    res.sendFile(path.join(photoDir(row.id), project.edited_file), error => { if (error && !res.headersSent) next(new ApiError(404, 'FILE_UNAVAILABLE', 'The edited photo is unavailable.')); });
  });
  app.use((req, res) => res.status(404).json({ error: { code: 'NOT_FOUND', message: 'Endpoint not found.' } }));
  app.use((error, _req, res, _next) => {
    if (res.headersSent) return;
    if (error instanceof multer.MulterError) {
      const size = error.code === 'LIMIT_FILE_SIZE';
      return res.status(size ? 413 : 400).json({ error: { code: error.code, message: size ? 'Photo exceeds the 12 MB limit.' : 'Invalid multipart upload.' } });
    }
    if (error.type === 'entity.too.large') return res.status(413).json({ error: { code: 'BODY_TOO_LARGE', message: 'Request body is too large.' } });
    if (error.type === 'entity.parse.failed') return res.status(400).json({ error: { code: 'INVALID_JSON', message: 'Request body must be valid JSON.' } });
    if (error instanceof ApiError) return res.status(error.status).json({ error: { code: error.code, message: error.message } });
    console.error('Photo API request failed:', error.message);
    res.status(500).json({ error: { code: 'SERVER_ERROR', message: 'The server could not complete the request.' } });
  });
  return { app, close: () => db.close() };
}
