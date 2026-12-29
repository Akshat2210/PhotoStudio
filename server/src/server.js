import http from 'node:http';
import https from 'node:https';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createPhotoApp } from './app.js';

const projectDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const host = process.env.PHOTO_HOST || '127.0.0.1';
const portText = process.env.PHOTO_PORT || '3847';
if (!/^\d+$/.test(portText) || Number(portText) < 1 || Number(portText) > 65535) throw new Error('PHOTO_PORT must be a port from 1 to 65535.');
const port = Number(portText);
const storageDir = path.resolve(process.env.PHOTO_STORAGE_DIR || path.join(projectDir, 'storage'));
const certPath = process.env.PHOTO_TLS_CERT;
const keyPath = process.env.PHOTO_TLS_KEY;
if (Boolean(certPath) !== Boolean(keyPath)) throw new Error('Set both PHOTO_TLS_CERT and PHOTO_TLS_KEY, or neither.');
const localOnly = ['127.0.0.1', '::1', 'localhost'].includes(host.toLowerCase());
if (!localOnly && !certPath && process.env.PHOTO_ALLOW_INSECURE_LAN !== '1') {
  throw new Error('LAN access requires TLS. Configure PHOTO_TLS_CERT and PHOTO_TLS_KEY, or explicitly set PHOTO_ALLOW_INSECURE_LAN=1 for trusted-network testing.');
}
if (!localOnly && !certPath) console.warn('WARNING: HTTP exposes the API token and photos on the network. Use only for trusted-network testing.');
const { app, close } = await createPhotoApp({ storageDir, token: process.env.PHOTO_API_TOKEN });
let server;
try {
  server = certPath
    ? https.createServer({ cert: await readFile(certPath), key: await readFile(keyPath) }, app)
    : http.createServer(app);
} catch (error) {
  close();
  throw error;
}
server.requestTimeout = 120_000;
server.headersTimeout = 30_000;
server.on('error', error => { console.error('Server error:', error.message); close(); process.exitCode = 1; });
server.listen(port, host, () => {
  console.log(`Photo server listening on ${certPath ? 'https' : 'http'}://${host}:${port}`);
  console.log(`Photo storage: ${storageDir}`);
});
let stopping = false;
function shutdown() {
  if (stopping) return;
  stopping = true;
  server.close(() => { close(); console.log('Photo server stopped.'); });
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
