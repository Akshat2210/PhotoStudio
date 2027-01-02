import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import https from 'node:https';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import sharp from 'sharp';
import { createHash, X509Certificate } from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';

const token = 'test-token-0123456789-abcdefghijklmnopqrstuvwxyz';

function openSsl() {
  const candidates = [process.env.OPENSSL_PATH,
    ...(process.platform === 'win32' ? ['C:/Program Files/Git/usr/bin/openssl.exe'] : []), 'openssl'].filter(Boolean);
  return candidates.find(candidate => spawnSync(candidate, ['version'], { encoding: 'utf8' }).status === 0);
}

function call(port, certificate, route, { method = 'GET', headers = {}, body, client = {}, agent } = {}) {
  return new Promise((resolve, reject) => {
    const request = https.request({ hostname: '127.0.0.1', port, path: route, method, ca: certificate, headers, ...client, agent }, response => {
      const chunks = [];
      response.on('data', chunk => chunks.push(chunk));
      response.on('end', () => resolve({ status: response.statusCode, data: Buffer.concat(chunks), reused: request.reusedSocket }));
    });
    request.setTimeout(10000, () => request.destroy(new Error('HTTPS request timed out')));
    request.on('error', reject);
    if (body) request.write(body);
    request.end();
  });
}

test('server reads an env file and supports verified HTTPS photo upload', async t => {
  const openssl = openSsl();
  if (!openssl) { t.skip('OpenSSL is required to generate the temporary test certificate.'); return; }
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gurukripa-https-test-'));
  let child,db,agent;
  try {
    const key = path.join(directory, 'test-key.pem');
    const cert = path.join(directory, 'test-cert.pem');
    const generated = spawnSync(openssl, ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
      '-keyout', key, '-out', cert, '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost,IP:127.0.0.1'],
    { encoding: 'utf8', timeout: 30000 });
    assert.equal(generated.status, 0, `Could not generate the temporary test certificate: ${generated.stderr}`);
    const caKey=path.join(directory,'device-ca-key.pem'),deviceCa=path.join(directory,'device-ca.pem');
    const make=(args)=>{const result=spawnSync(openssl,args,{encoding:'utf8',timeout:30000});assert.equal(result.status,0,`OpenSSL failed: ${result.stderr}`);};
    make(['req','-x509','-newkey','rsa:2048','-nodes','-days','1','-keyout',caKey,'-out',deviceCa,'-subj','/CN=Device Test CA','-addext','basicConstraints=critical,CA:TRUE','-addext','keyUsage=critical,keyCertSign,cRLSign']);
    const clientExt=path.join(directory,'client.cnf');await writeFile(clientExt,'basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=clientAuth\n');
    const makeClient=async name=>{const clientKey=path.join(directory,`${name}-key.pem`),csr=path.join(directory,`${name}.csr`),clientCert=path.join(directory,`${name}.pem`);
      make(['req','-new','-newkey','ec','-pkeyopt','ec_paramgen_curve:P-256','-nodes','-keyout',clientKey,'-out',csr,'-subj',`/CN=${name}`]);
      make(['x509','-req','-in',csr,'-CA',deviceCa,'-CAkey',caKey,'-set_serial',name==='phone1'?'1':'2','-out',clientCert,'-days','1','-extfile',clientExt]);
      return { cert:await readFile(clientCert),key:await readFile(clientKey) };};
    const phone1=await makeClient('phone1'),phone2=await makeClient('phone2');
    const probe = net.createServer();
    await new Promise((resolve, reject) => { probe.once('error', reject); probe.listen(0, '127.0.0.1', resolve); });
    const port = probe.address().port;
    await new Promise((resolve, reject) => probe.close(error => error ? reject(error) : resolve()));
    const envPath = path.join(directory, 'server.env');
    const slash = value => value.replaceAll('\\', '/');
    await writeFile(envPath, [
      `PHOTO_API_TOKEN=${token}`, 'PHOTO_HOST=127.0.0.1', `PHOTO_PORT=${port}`,
      `PHOTO_TLS_CERT="${slash(cert)}"`, `PHOTO_TLS_KEY="${slash(key)}"`,
      `PHOTO_CLIENT_CA="${slash(deviceCa)}"`,
      `PHOTO_STORAGE_DIR="${slash(path.join(directory, 'storage'))}"`, '',
    ].join('\n'));
    const env = { ...process.env };
    for (const name of Object.keys(env)) if (name.toUpperCase().startsWith('PHOTO_')) delete env[name];
    env.PHOTO_ENV_FILE = envPath;
    env.PHOTO_API_TOKEN = 'wrong-test-token-0123456789-abcdefghijklmnopqrstuvwxyz';
    env.PHOTO_HOST = '0.0.0.0';
    env.PHOTO_PORT = '1';
    env.PHOTO_TLS_CERT = path.join(directory, 'missing-cert.pem');
    env.PHOTO_TLS_KEY = path.join(directory, 'missing-key.pem');
    env.PHOTO_CLIENT_CA = path.join(directory, 'missing-device-ca.pem');
    env.PHOTO_STORAGE_DIR = path.join(directory, 'wrong-storage');
    child = spawn(process.execPath, [path.resolve('src/server.js')], { env, stdio: ['ignore', 'pipe', 'pipe'] });
    await new Promise((resolve, reject) => {
      const timeout = setTimeout(() => reject(new Error('HTTPS server startup timed out')), 15000);
      let stdout = '', stderr = '';
      child.stderr.on('data', data => { stderr += data; });
      child.once('error', error => { clearTimeout(timeout); reject(error); });
      child.once('exit', code => { clearTimeout(timeout); reject(new Error(`Server exited early (${code}): ${stderr}`)); });
      child.stdout.on('data', data => { stdout += data; if (stdout.includes('Photo server listening on https://')) { clearTimeout(timeout); resolve(); } });
    });
    const ca = await readFile(cert);
    await assert.rejects(call(port, ca, '/health'), /certificate|alert|socket|reset/i);
    assert.equal((await call(port, ca, '/health', {client:phone1})).status, 200);
    assert.equal((await call(port, ca, '/api/photos', {client:phone1})).status, 401);
    assert.equal((await call(port, ca, '/api/photos', {client:phone1,headers: { Authorization: `Bearer ${env.PHOTO_API_TOKEN}` } })).status, 401);
    assert.equal((await call(port, ca, '/api/device', {client:phone1,headers:{Authorization:`Bearer ${token}`,'X-Device-Name':'Phone One'}})).status,403);
    db=new DatabaseSync(path.join(directory,'storage','photos.sqlite'));
    const register=db.prepare('INSERT INTO device_certificates(fingerprint,public_key_hash,name,registered_at) VALUES (?,?,?,?)');
    const fingerprint=client=>createHash('sha256').update(new X509Certificate(client.cert).raw).digest('hex');
    register.run(fingerprint(phone1),'key-one','Phone One',new Date().toISOString());
    register.run(fingerprint(phone2),'key-two','Phone Two',new Date().toISOString());
    const auth={Authorization:`Bearer ${token}`};
    assert.equal(JSON.parse((await call(port,ca,'/api/device',{client:phone1,headers:auth})).data).device.name,'Phone One');
    assert.equal(JSON.parse((await call(port,ca,'/api/device',{client:phone2,headers:auth})).data).device.name,'Phone Two');
    await assert.rejects(call(port,ca,'/health',{client:{cert:ca,key:await readFile(key)}}),/certificate|alert|socket|reset|handshake/i);
    const image = await sharp({ create: { width: 4, height: 4, channels: 3, background: 'gold' } }).jpeg().toBuffer();
    const boundary = 'https-test-boundary';
    const body = Buffer.concat([
      Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="designId"\r\n\r\n00017\r\n`),
      Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="photo"; filename="test.jpg"\r\nContent-Type: image/jpeg\r\n\r\n`),
      image, Buffer.from(`\r\n--${boundary}--\r\n`),
    ]);
    const uploaded = await call(port, ca, '/api/photos', { client:phone1, method: 'POST', body, headers: {
      Authorization: `Bearer ${token}`, 'Content-Type': `multipart/form-data; boundary=${boundary}`, 'Content-Length': body.length,
    } });
    assert.equal(uploaded.status, 201);
    const photo = JSON.parse(uploaded.data).photo;
    assert.equal(photo.designId, '00017');
    const original = await call(port, ca, photo.originalUrl, { client:phone1, headers: { Authorization: `Bearer ${token}` } });
    assert.equal(original.status, 200);
    assert.deepEqual(original.data, image);
    await assert.rejects(call(port, undefined, '/health',{client:phone1}), /self-signed|certificate/i);
    agent=new https.Agent({keepAlive:true,maxSockets:1});
    assert.equal((await call(port,ca,'/api/device',{client:phone1,headers:auth,agent})).status,200);
    await new Promise(resolve=>setImmediate(resolve));
    db.prepare('UPDATE device_certificates SET revoked_at=? WHERE fingerprint=?').run(new Date().toISOString(),fingerprint(phone1));
    const revoked=await call(port,ca,'/api/device',{client:phone1,headers:auth,agent});
    assert.equal(revoked.status,403);assert.equal(revoked.reused,true);
    assert.equal((await call(port,ca,'/api/device',{client:phone2,headers:auth})).status,200);
  } finally {
    if(agent)agent.destroy();
    if(db)db.close();
    if (child && child.exitCode === null && child.signalCode === null) {
      const finished = new Promise(resolve => child.once('exit', resolve));
      child.kill(); await finished;
    }
    if (path.dirname(directory) === path.resolve(os.tmpdir()) && path.basename(directory).startsWith('gurukripa-https-test-')) {
      await rm(directory, { recursive: true, force: true });
    }
  }
});

test('an empty token in the env file overrides a token in the environment', async () => {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gurukripa-env-test-'));
  try {
    const envPath = path.join(directory, 'server.env');
    await writeFile(envPath, 'PHOTO_API_TOKEN=\n');
    const env = { ...process.env };
    for (const name of Object.keys(env)) if (name.toUpperCase().startsWith('PHOTO_')) delete env[name];
    Object.assign(env, { PHOTO_ENV_FILE: envPath, PHOTO_API_TOKEN: token, PHOTO_HOST: '127.0.0.1' });
    const result = spawnSync(process.execPath, [path.resolve('src/server.js')], { env, encoding: 'utf8', timeout: 5000 });
    assert.equal(result.status, 1);
    assert.match(result.stderr, /PHOTO_API_TOKEN must be at least 32 bytes/);
  } finally {
    if (path.dirname(directory) === path.resolve(os.tmpdir()) && path.basename(directory).startsWith('gurukripa-env-test-')) {
      await rm(directory, { recursive: true, force: true });
    }
  }
});
