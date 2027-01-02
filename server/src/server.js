import http from 'node:http';
import https from 'node:https';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseEnv } from 'node:util';
import { X509Certificate } from 'node:crypto';
import { createPhotoApp } from './app.js';

const projectDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const envFile = process.env.PHOTO_ENV_FILE ? path.resolve(process.env.PHOTO_ENV_FILE) : path.join(projectDir, '.env');
let fileSettings = {};
try {
  fileSettings = parseEnv(await readFile(envFile, 'utf8'));
} catch (error) {
  if (error.code !== 'ENOENT' || process.env.PHOTO_ENV_FILE) throw error;
}
const setting = name => Object.hasOwn(fileSettings, name) ? fileSettings[name] : process.env[name];
const host = setting('PHOTO_HOST') || '127.0.0.1';
const portText = setting('PHOTO_PORT') || '3847';
if (!/^\d+$/.test(portText) || Number(portText) < 1 || Number(portText) > 65535) throw new Error('PHOTO_PORT must be a port from 1 to 65535.');
const port = Number(portText);
const storageDir = path.resolve(setting('PHOTO_STORAGE_DIR') || path.join(projectDir, 'storage'));
const certPath = setting('PHOTO_TLS_CERT');
const keyPath = setting('PHOTO_TLS_KEY');
const clientCaPath = setting('PHOTO_CLIENT_CA');
if (Boolean(certPath) !== Boolean(keyPath)) throw new Error('Set both PHOTO_TLS_CERT and PHOTO_TLS_KEY, or neither.');
const localOnly = ['127.0.0.1', '::1', 'localhost'].includes(host.toLowerCase());
if (!localOnly && !certPath && setting('PHOTO_ALLOW_INSECURE_LAN') !== '1') {
  throw new Error('LAN access requires TLS. Configure PHOTO_TLS_CERT and PHOTO_TLS_KEY, or explicitly set PHOTO_ALLOW_INSECURE_LAN=1 for trusted-network testing.');
}
if (!localOnly && !certPath) console.warn('WARNING: HTTP exposes the API token and photos on the network. Use only for trusted-network testing.');
let clientCa;
if (certPath) {
  if (!clientCaPath) throw new Error('Set PHOTO_CLIENT_CA to the public device CA certificate before starting HTTPS.');
  clientCa = await readFile(clientCaPath);
  const caText = clientCa.toString('ascii');
  if (caText.includes('PRIVATE KEY') || (caText.match(/-----BEGIN CERTIFICATE-----/g) || []).length !== 1) throw new Error('PHOTO_CLIENT_CA must contain exactly one public CA certificate.');
  const authority = new X509Certificate(clientCa);
  if (!authority.ca || Date.now() < Date.parse(authority.validFrom) || Date.now() > Date.parse(authority.validTo)) throw new Error('PHOTO_CLIENT_CA must be a currently valid CA certificate.');
}
const { app, close } = await createPhotoApp({ storageDir, token: setting('PHOTO_API_TOKEN') });
let server;
try {
  if (certPath) {
    server = https.createServer({ cert: await readFile(certPath), key: await readFile(keyPath), ca: clientCa, requestCert: true, rejectUnauthorized: true }, app);
  } else server = http.createServer(app);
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
