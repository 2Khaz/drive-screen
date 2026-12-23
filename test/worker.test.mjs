import test from 'node:test';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import { readFile } from 'node:fs/promises';
import { generateKeyPairSync } from 'node:crypto';
import worker from '../worker/index.mjs';

const encode = value => Buffer.from(value).toString('base64url');
const secret = 'sample-session-secret-used-only-in-unit-tests';
async function session(id = 'owner', expiry = Math.floor(Date.now() / 1000) + 3600) {
  const data = `${encode(JSON.stringify({ alg: 'HS256' }))}.${encode(JSON.stringify({ aud: 'drive-screen', sub: id, name: id, exp: expiry }))}`;
  const key = await crypto.subtle.importKey('raw', Buffer.from(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return `${data}.${encode(await crypto.subtle.sign('HMAC', key, Buffer.from(data)))}`;
}
function database() {
  const sqlite = new DatabaseSync(':memory:');
  function prepare(sql) {
    let values = [];
    return {
      bind(...args) { values = args; return this; },
      async first() { return sqlite.prepare(sql).get(...values) || null; },
      async all() { return { results: sqlite.prepare(sql).all(...values) }; },
      async run() { return { meta: sqlite.prepare(sql).run(...values) }; },
    };
  }
  return { sqlite, prepare, async batch(statements) { sqlite.exec('BEGIN'); try { const results = []; for (const statement of statements) results.push(await statement.run()); sqlite.exec('COMMIT'); return results; } catch (e) { sqlite.exec('ROLLBACK'); throw e; } } };
}

test('owner auth, isolation, OAuth replay, signed commands, and direct-media authorization', async () => {
  const DB = database();
  DB.sqlite.exec(await readFile(new URL('../worker/migrations/0001_initial.sql', import.meta.url), 'utf8'));
  DB.sqlite.exec(await readFile(new URL('../worker/migrations/0002_audio_covers.sql', import.meta.url), 'utf8'));
  DB.sqlite.exec(await readFile(new URL('../worker/migrations/0003_native_devices.sql', import.meta.url), 'utf8'));
  const env = { DB, SESSION_SECRET: secret, DISCORD_ALLOWED_USERS: 'owner,second', DISCORD_CLIENT_ID: 'sample', DISCORD_CLIENT_SECRET: 'test-only', DISCORD_GUILD_ID: 'guild', FRONTEND_URL: 'https://example.github.io/drive-screen/', PUBLIC_API_URL: 'https://api.example.workers.dev', DRIVE_FOLDER_ID: 'test-folder' };
  const owner = await session();
  const second = await session('second');
  const request = (path, { token = owner, origin, method = 'GET', data, headers = {}, body } = {}) => worker.fetch(new Request(`https://api.example.workers.dev${path}`, {
    method, headers: { ...(token ? { authorization: `Bearer ${token}` } : {}), ...(origin ? { origin } : {}), ...(data === undefined ? {} : { 'content-type': 'application/json' }), ...headers }, ...(data === undefined ? {} : { body: JSON.stringify(data) }), ...(body === undefined ? {} : { body }),
  }), env);
  const originalFetch = globalThis.fetch;
  const rsa = generateKeyPairSync('rsa', { modulusLength: 2048 });
  env.GOOGLE_SERVICE_ACCOUNT_JSON = JSON.stringify({ client_email: 'sample@example.test', private_key: rsa.privateKey.export({ type: 'pkcs8', format: 'pem' }) });
  const outbound = [];
  let issuedTokens = 0;
  let rejectOldToken = false;
  let rejectNextList = false;
  const originalNow = Date.now;
  globalThis.fetch = async (input, options) => {
    const url = String(input); outbound.push(url);
    if (url.endsWith('/oauth2/token') && url.includes('discord')) return Response.json({ access_token: 'sample-discord-token' });
    if (url.endsWith('/users/@me')) return Response.json({ id: 'owner', username: 'owner' });
    if (url === 'https://oauth2.googleapis.com/token') return Response.json({ access_token: ++issuedTokens === 1 ? 'sample-drive-token' : 'sample-refreshed-token', expires_in: 3600 });
    if (url.startsWith('https://www.googleapis.com/drive/v3/files?')) { if (rejectNextList) { rejectNextList = false; return new Response(null, {status:401}); } if (rejectOldToken && options.headers.authorization === 'Bearer sample-drive-token') return new Response(null, {status:401}); assert.equal(options.headers.authorization, rejectOldToken ? 'Bearer sample-refreshed-token' : 'Bearer sample-drive-token'); return Response.json({ files: [{ id: 'file-one', name: 'Sample.mp4', size: '1024', capabilities: { canDownload: true } }, { id: 'audio-one', name: 'Sample.MP3', mimeType: 'audio/mpeg', size: '2048', capabilities: { canDownload: true } }] }); }
    throw new Error('Unexpected outbound request');
  };
  try {
    assert.equal((await request('/api/library', { token: null })).status, 401);
    assert.equal((await request('/api/bootstrap', { token: null })).status, 401);
    assert.equal((await request('/api/bootstrap', { token: await session('outsider') })).status, 401);
    assert.equal((await request('/api/session/renew', { token: null, method: 'POST' })).status, 401);
    assert.equal((await request('/api/session/renew', { token: await session('owner', 1), method: 'POST' })).status, 401);
    const renewal = await (await request('/api/session/renew', { token: await session('owner', Math.floor(Date.now()/1000)+120), method: 'POST' })).json();
    assert.equal((await request('/api/me', { token: renewal.session })).status, 200);
    const renewedClaims = JSON.parse(Buffer.from(renewal.session.split('.')[1], 'base64url'));
    assert.ok(renewedClaims.exp > Math.floor(Date.now()/1000)+7*3600);
    assert.equal((await request('/api/me', { token: owner + 'tampered' })).status, 401);
    assert.equal((await request('/api/me', { token: await session('outsider') })).status, 401);
    assert.equal((await request('/api/me', { token: await session('owner', 1) })).status, 401);
    assert.equal((await request('/api/me', { origin: 'https://evil.example' })).status, 403);
    const me = await request('/api/me', { origin: 'https://example.github.io' });
    assert.equal(me.headers.get('access-control-allow-origin'), 'https://example.github.io');
    assert.equal(me.headers.get('cache-control'), 'private, no-store');
    const created = await request('/api/playlists', { method: 'POST', data: { name: 'Sample', items: ['file-one'] } });
    assert.equal(created.status, 201); const entry = await created.json();
    assert.deepEqual(await (await request('/api/playlists', { token: second })).json(), []);
    assert.equal((await request(`/api/playlists/${entry.id}`, { token: second, method: 'DELETE' })).status, 404);
    assert.equal((await request(`/api/playlists/${entry.id}`, { token: second, method: 'PUT', data: { name: 'bad', items: [] } })).status, 404);
    assert.equal((await request('/api/playlists', { method: 'POST', data: { name: 'bad', items: ['duplicate', 'duplicate'] } })).status, 400);
    assert.equal((await request('/api/playlists', { method: 'POST', headers: { 'content-type': 'application/json' }, body: 'x'.repeat(130 * 1024) })).status, 413);
    assert.equal((await request(`/api/playlists/${entry.id}`, { method: 'PUT', data: { name: 'Renamed', items: [] } })).status, 200);
    assert.equal((await request(`/api/playlists/${entry.id}`, { method: 'DELETE' })).status, 204);
    const verifier = encode(crypto.getRandomValues(new Uint8Array(32)));
    const challenge = encode(await crypto.subtle.digest('SHA-256', Buffer.from(verifier)));
    const start = await request(`/auth/start?challenge=${challenge}`, { token: null });
    const state = new URL(start.headers.get('location')).searchParams.get('state');
    const callback = await request(`/auth/callback?state=${state}&code=sample`, { token: null });
    const ticket = new URLSearchParams(new URL(callback.headers.get('location')).hash.slice(1)).get('ticket');
    assert.ok(ticket);
    assert.equal((await request(`/auth/callback?state=${state}&code=sample`, { token: null })).status, 400);
    assert.equal((await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket, verifier: encode(crypto.getRandomValues(new Uint8Array(32))) } })).status, 401);
    assert.equal((await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket, verifier } })).status, 200);
    assert.equal((await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket, verifier } })).status, 401);
    const nativeTicket = encode(crypto.getRandomValues(new Uint8Array(32)));
    assert.equal((await request('/api/native/approve', { token: null, method: 'POST', data: { ticket: nativeTicket, challenge } })).status, 401);
    assert.equal((await request('/api/native/approve', { method: 'POST', data: { ticket: 'invalid', challenge } })).status, 400);
    assert.equal((await request('/api/native/approve', { method: 'POST', data: { ticket: nativeTicket, challenge } })).status, 200);
    assert.equal((await request('/api/native/approve', { method: 'POST', data: { ticket: nativeTicket, challenge: 'x'.repeat(43) } })).status, 409);
    assert.equal((await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket: nativeTicket, verifier: 'x'.repeat(43) } })).status, 401);
    const nativeLogin = await (await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket: nativeTicket, verifier } })).json();
    assert.equal((await (await request('/api/me', { token: nativeLogin.session })).json()).id, 'owner');
    assert.equal((await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket: nativeTicket, verifier } })).status, 401);
    const expiredNative = encode(crypto.getRandomValues(new Uint8Array(32)));
    await request('/api/native/approve', { method: 'POST', data: { ticket: expiredNative, challenge } });
    DB.sqlite.prepare('UPDATE login_tickets SET expires = 1 WHERE ticket = ?').run(expiredNative);
    assert.equal((await request('/api/auth/redeem', { token: null, method: 'POST', data: { ticket: expiredNative, verifier } })).status, 401);
    assert.equal((await request('/api/media-auth/not-shared')).status, 404);
    const media = await (await request('/api/media-auth/file-one')).json();
    assert.equal(media.token, 'sample-drive-token');
    assert.equal(media.file.size, 1024);
    assert.equal((await (await request('/api/media-auth/audio-one')).json()).file.kind, 'audio');
    const image = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aB1kAAAAASUVORK5CYII=';
    assert.equal((await request('/api/audio-covers/audio-one', { method: 'PUT', data: { image } })).status, 200);
    const cover = await request('/api/audio-covers/audio-one');
    assert.equal(cover.headers.get('content-type'), 'image/png');
    assert.equal(Buffer.from(await cover.arrayBuffer()).toString('base64'), image);
    assert.equal((await request('/api/audio-covers/audio-one', { token: second })).status, 404);
    const initial = await request('/api/bootstrap');
    assert.equal(initial.headers.get('cache-control'), 'private, no-store');
    const bootstrap = await initial.json();
    assert.equal(bootstrap.user.id, 'owner');
    assert.equal(bootstrap.mediaAccess.token, 'sample-drive-token');
    assert.ok(bootstrap.files.find(file => file.id === 'audio-one').coverVersion > 0);
    const other = await (await request('/api/bootstrap', { token: second })).json();
    assert.equal(other.files.find(file => file.id === 'audio-one').coverVersion, 0);
    assert.deepEqual(other.playlists, []);
    assert.ok((await (await request('/api/library')).json()).find(f => f.id === 'audio-one').coverVersion > 0);
    assert.equal((await request('/api/audio-covers/audio-one', { method: 'PUT', data: { image: btoa('not an image') } })).status, 400);
    assert.equal((await request('/api/audio-covers/file-one', { method: 'PUT', data: { image } })).status, 404);
    assert.equal((await request('/api/audio-covers/not-shared', { method: 'PUT', data: { image } })).status, 404);
    assert.equal((await request('/api/audio-covers/audio-one', { token: second, method: 'DELETE' })).status, 204);
    assert.equal((await request('/api/audio-covers/audio-one')).status, 200);
    assert.equal((await request('/api/audio-covers/audio-one', { method: 'DELETE' })).status, 204);
    assert.equal((await request('/api/audio-covers/audio-one')).status, 404);
    assert.ok(outbound.every(url => !url.includes('alt=media') && !url.includes('access_token=')));
    assert.equal((await request('/media/file-one')).status, 404);
    rejectOldToken = true;
    Date.now = () => originalNow() + 31000; // Expire the folder cache before renewal.
    const renewedResponses = await Promise.all([request('/api/media-auth/file-one?refresh=1'), request('/api/media-auth/file-one?refresh=1')]);
    const renewed = await renewedResponses[0].json();
    assert.equal((await renewedResponses[1].json()).token, 'sample-refreshed-token');
    assert.equal(renewed.token, 'sample-refreshed-token', 'a Google 401 must force an actual new token');
    assert.equal(issuedTokens, 2);
    rejectNextList = true;
    assert.equal((await request('/api/library?refresh')).status, 200, 'folder listing renews a rejected token too');
    assert.equal(issuedTokens, 3);
    Date.now = originalNow;
    const pair = await crypto.subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify']);
    env.DISCORD_PUBLIC_KEY = Buffer.from(await crypto.subtle.exportKey('raw', pair.publicKey)).toString('hex');
    async function signed(event, timestamp = String(Math.floor(Date.now() / 1000))) {
      const body = JSON.stringify(event);
      const signature = Buffer.from(await crypto.subtle.sign('Ed25519', pair.privateKey, Buffer.from(timestamp + body))).toString('hex');
      return request('/interactions', { token: null, method: 'POST', body, headers: { 'x-signature-ed25519': signature, 'x-signature-timestamp': timestamp } });
    }
    assert.deepEqual(await (await signed({ type: 1 })).json(), { type: 1 });
    assert.equal((await signed({ type: 1 }, '1')).status, 401);
    const command = { type: 2, data: { name: '시청' }, guild_id: 'guild', member: { user: { id: 'owner' } } };
    assert.deepEqual(await (await signed(command)).json(), { type: 12 });
    assert.equal((await (await signed({ ...command, guild_id: 'other' })).json()).data.flags, 64);
    assert.equal((await request('/interactions', { token: null, method: 'POST', data: { type: 1 } })).status, 401);
  } finally { Date.now = originalNow; globalThis.fetch = originalFetch; DB.sqlite.close(); }
});

test('remembered native devices restore expired access, consume challenges once, and honor revocation', async () => {
  const DB=database();DB.sqlite.exec(await readFile(new URL('../worker/migrations/0003_native_devices.sql',import.meta.url),'utf8'));
  const env={DB,SESSION_SECRET:secret,DISCORD_ALLOWED_USERS:'owner,second'};
  const owner=await session(),second=await session('second');
  const request=(path,body,token='',method='POST')=>worker.fetch(new Request('https://api.example/api/'+path,{method,headers:{...(token?{authorization:'Bearer '+token}:{}),...(body?{'content-type':'application/json'}:{})},...(body?{body:JSON.stringify(body)}:{})}),env);
  const pair=await crypto.subtle.generateKey({name:'RSASSA-PKCS1-v1_5',modulusLength:2048,publicExponent:new Uint8Array([1,0,1]),hash:'SHA-256'},true,['sign','verify']);
  const publicKey=encode(await crypto.subtle.exportKey('spki',pair.publicKey));
  const originalNow=Date.now;
  try{
    assert.equal((await request('native/devices',{publicKey})).status,401);
    const first=await(await request('native/devices',{publicKey,label:'Sample Android'},owner)).json();
    assert.ok(first.deviceId);assert.equal((await request('me',null,first.session,'GET')).status,200);
    const again=await(await request('native/devices',{publicKey},owner)).json();assert.equal(again.deviceId,first.deviceId);
    assert.equal((await request('native/devices/'+first.deviceId,null,second,'DELETE')).status,404);
    assert.deepEqual(await(await request('native/devices',null,second,'GET')).json(),[]);
    Date.now=()=>originalNow()+400*86400000;
    assert.equal((await request('me',null,first.session,'GET')).status,401,'short access expires normally');
    const challenge=await(await request('native/challenge',{deviceId:first.deviceId})).json();
    const sign=nonce=>crypto.subtle.sign('RSASSA-PKCS1-v1_5',pair.privateKey,Buffer.from(`drive-screen-device-login/v1\n${first.deviceId}\n${nonce}`));
    const proof={deviceId:first.deviceId,nonce:challenge.nonce,signature:encode(await sign(challenge.nonce))};
    assert.equal((await request('native/token',{...proof,signature:'A'.repeat(proof.signature.length)})).status,401);
    const concurrent=await Promise.all([request('native/token',proof),request('native/token',proof)]);
    assert.deepEqual(concurrent.map(r=>r.status).sort(),[200,401]);
    const restored=await concurrent.find(r=>r.status===200).json();
    assert.equal((await request('me',null,restored.session,'GET')).status,200,'device survives idle time without Discord');
    assert.equal((await request('native/token',proof)).status,401);
    const stale=await(await request('native/challenge',{deviceId:first.deviceId})).json();
    DB.sqlite.prepare('UPDATE native_challenges SET expires = 1 WHERE nonce = ?').run(stale.nonce);
    const expired=await request('native/token',{deviceId:first.deviceId,nonce:stale.nonce,signature:encode(await sign(stale.nonce))});assert.equal((await expired.json()).code,'challenge_expired');
    assert.equal((await request('native/devices/'+first.deviceId,null,restored.session,'DELETE')).status,204);
    assert.equal((await request('me',null,restored.session,'GET')).status,401,'revocation also rejects issued device access');
    assert.equal((await(await request('native/challenge',{deviceId:first.deviceId})).json()).code,'device_revoked');
    Date.now=originalNow;
    const newDevice=await(await request('native/devices',{publicKey},owner)).json();
    env.DISCORD_ALLOWED_USERS='second';
    assert.equal((await request('native/challenge',{deviceId:newDevice.deviceId})).status,401,'removed account cannot silently reconnect');
  }finally{Date.now=originalNow;DB.sqlite.close();}
});
