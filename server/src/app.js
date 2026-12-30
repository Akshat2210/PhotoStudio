import express from 'express';
import multer from 'multer';
import sharp from 'sharp';
import { DatabaseSync } from 'node:sqlite';
import { randomUUID, timingSafeEqual } from 'node:crypto';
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

export async function createPhotoApp({ storageDir, token }) {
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
    CREATE INDEX IF NOT EXISTS photo_categories_category ON photo_categories(category_id);`);
  const insert = db.prepare('INSERT INTO photos (id,design_id,created_at,width,height,original_bytes,mime_type,extension) VALUES (?,?,?,?,?,?,?,?)');
  const find = db.prepare('SELECT * FROM photos WHERE id=?');
  const setDesign = db.prepare('UPDATE photos SET design_id=? WHERE id=?');
  const listAll = db.prepare('SELECT * FROM photos ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?');
  const listDesign = db.prepare('SELECT * FROM photos WHERE design_id=? ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?');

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
    next();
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
      insert.run(id, designId, new Date().toISOString(), metadata.width, metadata.height, req.file.size, mimeType, extension);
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
    setDesign.run(designId, row.id);
    res.json({ photo: publicPhoto(find.get(row.id)) });
  });
  app.get('/api/photos/:id/original', (req, res, next) => {
    const row = getPhoto(req);
    res.type(row.mime_type).sendFile(path.join(imagesDir, row.id, `original.${row.extension}`), error => {
      if (error && !res.headersSent) next(new ApiError(404, 'FILE_UNAVAILABLE', 'The original photo is unavailable.'));
    });
  });
  app.get('/api/photos/:id/thumbnail', (req, res, next) => {
    const row = getPhoto(req);
    res.type('image/webp').sendFile(path.join(imagesDir, row.id, 'thumbnail.webp'), error => {
      if (error && !res.headersSent) next(new ApiError(404, 'FILE_UNAVAILABLE', 'The thumbnail is unavailable.'));
    });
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
