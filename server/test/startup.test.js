import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import net from 'node:net';
import os from 'node:os';
import { mkdtemp, rm } from 'node:fs/promises';
import path from 'node:path';

function startWith(environment) {
  return spawnSync(process.execPath, [path.resolve('src/server.js')], {
    encoding: 'utf8', timeout: 5000,
    env: { ...process.env, PHOTO_ENV_FILE: path.resolve('test/fixtures/empty.env'), PHOTO_TLS_CERT: '', PHOTO_TLS_KEY: '', PHOTO_CLIENT_CA: '', PHOTO_ALLOW_INSECURE_LAN: '', ...environment },
  });
}

test('refuses to start without a strong API token', () => {
  const result = startWith({ PHOTO_HOST: '127.0.0.1', PHOTO_API_TOKEN: '' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /PHOTO_API_TOKEN must be at least 32 bytes/);
});

test('refuses unencrypted network binding without explicit test override', () => {
  const result = startWith({ PHOTO_HOST: '0.0.0.0', PHOTO_API_TOKEN: 'test-token-0123456789-abcdefghijklmnopqrstuvwxyz' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /LAN access requires TLS/);
});

test('refuses HTTPS startup without a device CA', () => {
  const result=startWith({PHOTO_HOST:'127.0.0.1',PHOTO_API_TOKEN:'test-token-0123456789-abcdefghijklmnopqrstuvwxyz',PHOTO_TLS_CERT:'unused.pem',PHOTO_TLS_KEY:'unused-key.pem'});
  assert.equal(result.status,1);assert.match(result.stderr,/PHOTO_CLIENT_CA/);
});

test('standalone server starts on localhost and responds', async () => {
  const probe = net.createServer();
  await new Promise((resolve, reject) => { probe.once('error', reject); probe.listen(0, '127.0.0.1', resolve); });
  const port = probe.address().port;
  await new Promise((resolve, reject) => probe.close(error => error ? reject(error) : resolve()));
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gurukripa-photo-start-'));
  const child = spawn(process.execPath, [path.resolve('src/server.js')], {
    env: { ...process.env, PHOTO_ENV_FILE: path.resolve('test/fixtures/empty.env'), PHOTO_HOST: '127.0.0.1', PHOTO_PORT: String(port), PHOTO_TLS_CERT: '', PHOTO_TLS_KEY: '',
      PHOTO_ALLOW_INSECURE_LAN: '', PHOTO_STORAGE_DIR: directory,
      PHOTO_API_TOKEN: 'test-token-0123456789-abcdefghijklmnopqrstuvwxyz' },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  try {
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Server startup timed out')), 10000);
      child.once('error', error => { clearTimeout(timer); reject(error); });
      child.once('exit', code => { clearTimeout(timer); reject(new Error(`Server exited early: ${code}`)); });
      child.stdout.on('data', chunk => {
        if (chunk.toString().includes('Photo server listening')) { clearTimeout(timer); resolve(); }
      });
    });
    assert.equal((await fetch(`http://127.0.0.1:${port}/health`)).status, 200);
    assert.equal((await fetch(`http://127.0.0.1:${port}/api/photos`)).status, 401);
    assert.equal((await fetch(`http://127.0.0.1:${port}/api/photos`,{headers:{Authorization:'Bearer test-token-0123456789-abcdefghijklmnopqrstuvwxyz'}})).status, 403);
  } finally {
    if (child.exitCode === null && child.signalCode === null) {
      const finished = new Promise(resolve => child.once('exit', resolve));
      child.kill();
      await finished;
    }
    if (path.dirname(directory) === path.resolve(os.tmpdir()) && path.basename(directory).startsWith('gurukripa-photo-start-')) {
      await rm(directory, { recursive: true, force: true });
    }
  }
});
