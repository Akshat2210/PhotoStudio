import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import sharp from 'sharp';
import { randomUUID } from 'node:crypto';
import { createPhotoApp } from '../src/app.js';

const token = 'test-token-0123456789-abcdefghijklmnopqrstuvwxyz';
let directory, state, server, base;

async function start() {
  state = await createPhotoApp({ storageDir: directory, token, requireDevice: false });
  server = state.app.listen(0, '127.0.0.1');
  await new Promise((resolve, reject) => { server.once('listening', resolve); server.once('error', reject); });
  base = `http://127.0.0.1:${server.address().port}`;
}
async function stop() {
  await new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve()));
  state.close();
}
function request(route, options = {}) {
  return fetch(`${base}${route}`, { ...options, headers: { Authorization: `Bearer ${token}`, ...options.headers } });
}
function form(bytes, type, designId) {
  const data = new FormData();
  if (designId !== undefined) data.append('designId', designId);
  data.append('photo', new Blob([bytes], { type }), 'phone-upload');
  return data;
}

before(async () => { directory = await mkdtemp(path.join(os.tmpdir(), 'gurukripa-photo-test-')); await start(); });
after(async () => {
  if (server?.listening) await stop();
  if (directory && path.dirname(directory) === path.resolve(os.tmpdir()) && path.basename(directory).startsWith('gurukripa-photo-test-')) {
    await rm(directory, { recursive: true, force: true });
  }
});

test('health is available, but photo endpoints require the token', async () => {
  assert.equal((await fetch(`${base}/health`)).status, 200);
  assert.equal((await fetch(`${base}/api/photos`)).status, 401);
  assert.equal((await request('/api/photos', { headers: { Authorization: 'Bearer wrong' } })).status, 401);
});

test('upload preserves original, generates a thumbnail, and supports design lookup after restart', async () => {
  const original = await sharp({ create: { width: 640, height: 320, channels: 3, background: '#bc8c49' } }).jpeg().toBuffer();
  const uploaded = await request('/api/photos', { method: 'POST', body: form(original, 'image/jpeg', '00017') });
  assert.equal(uploaded.status, 201);
  const { photo } = await uploaded.json();
  assert.equal(photo.designId, '00017');
  assert.equal(photo.mimeType, 'image/jpeg');
  assert.equal(photo.width, 640);
  const downloaded = await request(photo.originalUrl);
  assert.equal(downloaded.status, 200);
  assert.deepEqual(Buffer.from(await downloaded.arrayBuffer()), original);
  const thumb = await request(photo.thumbnailUrl);
  assert.equal(thumb.status, 200);
  const thumbMeta = await sharp(Buffer.from(await thumb.arrayBuffer())).metadata();
  assert.equal(thumbMeta.format, 'webp');
  assert.equal(thumbMeta.width, 480);
  await stop(); await start();
  const listing = await (await request('/api/photos?designId=00017')).json();
  assert.deepEqual(listing.photos.map(item => item.id), [photo.id]);
  const notFound = await (await request('/api/photos?designId=17')).json();
  assert.equal(notFound.photos.length, 0);
});

test('an unlinked photo can be stored without a Design ID', async () => {
  const png = await sharp({ create: { width: 5, height: 5, channels: 3, background: 'red' } }).png().toBuffer();
  const response = await request('/api/photos', { method: 'POST', body: form(png, 'image/png') });
  assert.equal(response.status, 201);
  const { photo } = await response.json();
  assert.equal(photo.designId, null);
  const linked = await request(`/api/photos/${photo.id}`, { method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ designId: 'ABC-01' }) });
  assert.equal(linked.status, 200);
  assert.equal((await linked.json()).photo.designId, 'ABC-01');
  assert.equal((await (await request(photo.originalUrl)).arrayBuffer()).byteLength, png.length);
});

test('rejects corrupt or unsupported uploads and oversized files', async () => {
  const bad = await request('/api/photos', { method: 'POST', body: form(Buffer.from('not an image'), 'image/jpeg') });
  assert.equal(bad.status, 415);
  const svg = Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" width="5" height="5"></svg>');
  assert.equal((await request('/api/photos', { method: 'POST', body: form(svg, 'image/svg+xml') })).status, 415);
  const tooLarge = Buffer.alloc(12 * 1024 * 1024 + 1);
  assert.equal((await request('/api/photos', { method: 'POST', body: form(tooLarge, 'image/jpeg') })).status, 413);
  assert.equal((await request('/api/photos/not-a-uuid/original')).status, 404);
});

test('validates metadata and pagination', async () => {
  const png = await sharp({ create: { width: 2, height: 2, channels: 3, background: 'blue' } }).png().toBuffer();
  assert.equal((await request('/api/photos', { method: 'POST', body: form(png, 'image/png', 'x'.repeat(51)) })).status, 400);
  assert.equal((await request('/api/photos?limit=101')).status, 400);
  assert.equal((await request('/api/photos?offset=-1')).status, 400);
});

test('nested categories organize existing photos safely across restart', async () => {
  const png = await sharp({ create: { width: 3, height: 3, channels: 3, background: 'gold' } }).png().toBuffer();
  const photo = (await (await request('/api/photos', { method: 'POST', body: form(png, 'image/png', '00042') })).json()).photo;
  const json = (method, body) => ({ method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const make = async (name, parentId = null) => {
    const response = await request('/api/categories', json('POST', { name, parentId }));
    assert.equal(response.status, 201); return (await response.json()).category;
  };
  const root = await make('Jewellery');
  const child = await make('Earrings', root.id);
  const leaf = await make('Jhumka', child.id);
  assert.equal((await request('/api/categories', json('POST', { name: 'earrings', parentId: root.id }))).status, 409);
  assert.equal((await request(`/api/categories/${root.id}`, json('PUT', { parentId: leaf.id }))).status, 409);
  assert.equal((await request(`/api/categories/${root.id}`, { method: 'DELETE' })).status, 409);
  let uncategorized = (await (await request('/api/photos?categoryId=uncategorized')).json()).photos;
  assert.ok(uncategorized.some(p => p.id === photo.id));
  assert.equal((await request(`/api/photos/${photo.id}/category`, json('PUT', { categoryId: leaf.id }))).status, 200);
  assert.equal((await request(`/api/categories/${leaf.id}`, { method: 'DELETE' })).status, 409);
  assert.equal((await request(`/api/categories/${leaf.id}`, json('PUT', { name: 'Bridal' }))).status, 200);
  assert.equal((await request(`/api/categories/${leaf.id}`, json('PUT', { parentId: root.id }))).status, 200);
  await stop(); await start();
  const categories = (await (await request('/api/categories')).json()).categories;
  assert.equal(categories.find(c => c.id === leaf.id).parentId, root.id);
  const listing = (await (await request(`/api/photos?categoryId=${leaf.id}&designId=00042`)).json()).photos;
  assert.deepEqual(listing.map(p => p.id), [photo.id]);
  assert.deepEqual(Buffer.from(await (await request(photo.originalUrl)).arrayBuffer()), png);
  uncategorized = (await (await request('/api/photos?categoryId=uncategorized')).json()).photos;
  assert.ok(!uncategorized.some(p => p.id === photo.id));
  assert.equal((await request(`/api/photos/${photo.id}/category`, json('PUT', { categoryId: null }))).status, 200);
  assert.equal((await request(`/api/categories/${leaf.id}`, { method: 'DELETE' })).status, 204);
});

test('editable projects preserve originals and layers and reject stale updates', async () => {
  const original = await sharp({ create: { width: 5, height: 5, channels: 3, background: 'blue' } }).png().toBuffer();
  const edited = await sharp({ create: { width: 5, height: 5, channels: 3, background: 'red' } }).jpeg().toBuffer();
  const replacement = await sharp({ create: { width: 5, height: 5, channels: 3, background: 'gold' } }).jpeg().toBuffer();
  const id = randomUUID(), firstOp = randomUUID();
  const projectForm = (revision, operation, layers, newImage, source) => {
    const data = new FormData(); data.append('revision', String(revision)); data.append('operation', operation);
    data.append('designId', '00017'); data.append('layers', JSON.stringify(layers));
    if (source) data.append('original', new Blob([source]), 'original');
    data.append('edited', new Blob([newImage]), 'edited'); return data;
  };
  let response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(0, firstOp, { price: '100', qrPrefix: 'ID:' }, edited, original) });
  assert.equal(response.status, 201);
  assert.equal((await response.json()).revision, 1);
  response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(0, firstOp, { price: '100', qrPrefix: 'ID:' }, edited, original) });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).revision, 1);
  response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(0, firstOp, { price: 'different' }, edited, original) });
  assert.equal(response.status, 409);
  const secondOp = randomUUID();
  response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(1, secondOp, { price: '200', qrPrefix: 'ID:' }, replacement) });
  assert.equal(response.status, 200);
  response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(1, randomUUID(), { price: 'stale' }, edited) });
  assert.equal(response.status, 409);
  await stop(); await start();
  const project = await (await request(`/api/photos/${id}/project`)).json();
  assert.equal(project.revision, 2); assert.equal(project.layers.price, '200'); assert.equal(project.layers.qrPrefix, 'ID:');
  assert.equal(project.photo.designId, '00017');
  assert.deepEqual(Buffer.from(await (await request(`/api/photos/${id}/original`)).arrayBuffer()), original);
  assert.deepEqual(Buffer.from(await (await request(`/api/photos/${id}/edited`)).arrayBuffer()), replacement);
  assert.equal((await request(`/api/photos/${id}/thumbnail`)).status, 200);
  const firstStatus = await (await request(`/api/projects/${id}/operations/${firstOp}`)).json();
  assert.equal(firstStatus.revision, 1); assert.equal(firstStatus.currentRevision, 2);
  response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(0, firstOp, { price: '100', qrPrefix: 'ID:' }, edited, original) });
  assert.equal(response.status, 200); assert.equal((await response.json()).revision, 1);
  assert.equal((await (await request(`/api/photos/${id}/project`)).json()).revision, 2);
  assert.equal((await (await request(`/api/projects/${id}/operations/${randomUUID()}`)).json()).status, 'unknown');
  const competing = await Promise.all([
    request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(2, randomUUID(), { price: '300' }, edited) }),
    request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(2, randomUUID(), { price: '400' }, replacement) }),
  ]);
  assert.deepEqual(competing.map(result => result.status).sort(), [200, 409]);
  const afterRace = await (await request(`/api/photos/${id}/project`)).json();
  assert.equal(afterRace.revision, 3);
  assert.equal((await request(`/api/photos/${id}/edited`)).status, 200);
  const relink = await request(`/api/photos/${id}`, { method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ designId: '00018' }) });
  assert.equal(relink.status, 200);
  const statusAfterRelink = await (await request(`/api/projects/${id}/operations/${secondOp}`)).json();
  assert.equal(statusAfterRelink.revision, 2); assert.equal(statusAfterRelink.currentRevision, 4);
  response = await request(`/api/projects/${id}`, { method: 'PUT', body: projectForm(3, randomUUID(), { price: 'outdated design' }, edited) });
  assert.equal(response.status, 409);
  assert.equal((await (await request(`/api/photos/${id}/project`)).json()).photo.designId, '00018');
});

test('first-save retry preserves an interrupted photo directory', async () => {
  const id = randomUUID(), operation = randomUUID();
  const orphan = path.join(directory, 'photos', id);
  await mkdir(orphan); await writeFile(path.join(orphan, 'unconfirmed-original'), 'keep this file');
  await stop(); await start();
  const image = await sharp({ create: { width: 3, height: 3, channels: 3, background: 'red' } }).png().toBuffer();
  const data = new FormData(); data.append('revision', '0'); data.append('operation', operation);
  data.append('designId', 'recover'); data.append('layers', '{}');
  data.append('original', new Blob([image]), 'original.png'); data.append('edited', new Blob([image]), 'edited.png');
  const response = await request(`/api/projects/${id}`, { method: 'PUT', body: data });
  assert.equal(response.status, 201);
  assert.equal(await readFile(path.join(orphan, 'unconfirmed-original'), 'utf8'), 'keep this file');
  assert.equal((await (await request(`/api/projects/${id}/operations/${operation}`)).json()).revision, 1);
});

test('default and custom QR codes resolve to designs and retain legacy codes', async () => {
  const json = body => ({ method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const values = async value => (await (await request('/api/qr/resolve?value='+encodeURIComponent(value))).json()).matches.map(item => item.designId).sort();
  let codes = await (await request('/api/designs/D100/qr-codes')).json();
  assert.equal(codes.codes[0].code, 'D100_default');
  assert.equal((await request('/api/designs/D100/qr-codes', json({code:'ID:custom-001'}))).status, 201);
  assert.equal((await request('/api/designs/D100/qr-codes', json({code:'custom-002'}))).status, 201);
  assert.equal((await request('/api/designs/D100/qr-codes', json({code:'ID:D100_default'}))).status, 201);
  assert.equal((await request('/api/designs/D200/qr-codes', json({code:'custom-002'}))).status, 409);
  codes = await (await request('/api/designs/D100/qr-codes')).json();
  assert.deepEqual(codes.codes.map(item=>item.code).sort(), ['D100_default','ID:D100_default','ID:custom-001','custom-002'].sort());
  assert.deepEqual(await values('D100_default'), ['D100']);
  assert.deepEqual(await values('ID:custom-001'), ['D100']);
  assert.deepEqual(await values('ID:D100_default'), ['D100']);
  assert.deepEqual(await values('D100'), ['D100']);
  assert.equal((await request('/api/designs/D400/qr-codes', json({code:'D100'}))).status, 201);
  assert.deepEqual(await values('D100'), ['D100','D400']);
  assert.deepEqual(await values('not-registered'), []);
  assert.equal((await request('/api/designs/D100/qr-codes', json({code:'  custom  '}))).status, 201);
  assert.deepEqual(await values('  custom  '), ['D100']);
  const remove = body => ({ method:'DELETE', headers:{'Content-Type':'application/json'},body:JSON.stringify(body) });
  assert.equal((await request('/api/designs/D100/qr-codes',remove({code:'D100_default'}))).status,409);
  assert.equal((await request('/api/designs/D100/qr-codes',remove({code:'custom-002'}))).status,204);
  assert.deepEqual(await values('custom-002'),[]);
  const image=await sharp({create:{width:3,height:3,channels:3,background:'red'}}).png().toBuffer();
  const id=randomUUID(), operation=randomUUID(), data=new FormData();
  data.append('revision','0');data.append('operation',operation);data.append('designId','D300');
  data.append('layers',JSON.stringify({design:'D300',showQr:true,qrValue:'customer-label',qrDesign:'D300',qrPrefix:''}));
  data.append('original',new Blob([image]),'original');data.append('edited',new Blob([image]),'edited');
  assert.equal((await request(`/api/projects/${id}`,{method:'PUT',body:data})).status,201);
  const legacyId=randomUUID(), legacy=new FormData(); legacy.append('revision','0');legacy.append('operation',randomUUID());legacy.append('designId','OLD01');
  legacy.append('layers',JSON.stringify({design:'OLD01',showQr:true,qrPrefix:'ID:'}));
  legacy.append('original',new Blob([image]),'original');legacy.append('edited',new Blob([image]),'edited');
  assert.equal((await request(`/api/projects/${legacyId}`,{method:'PUT',body:legacy})).status,201);
  await stop(); await start();
  assert.deepEqual(await values('customer-label'),['D300']);
  assert.deepEqual(await values('D300_default'),['D300']);
  assert.deepEqual(await values('ID:OLD01'),['OLD01']);
  assert.equal((await (await request(`/api/photos/${legacyId}/project`)).json()).layers.qrPrefix,'ID:');
});
