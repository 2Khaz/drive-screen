import test from 'node:test';
import assert from 'node:assert/strict';
import { build } from 'esbuild';

const origin = 'https://player.example/drive-screen/';
globalThis.location = new URL(origin);
const worker = new EventTarget();
worker.controller = { scriptURL: origin + 'audio-sw.js?v=2' };
worker.register = async () => ({ scope: origin });
Object.defineProperty(navigator, 'serviceWorker', { value: worker, configurable: true });
const built = await build({ entryPoints: ['frontend/audio.js'], bundle: true, write: false, platform: 'node', format: 'esm', plugins: [{ name: 'isolated-transport', setup(builder) {
  builder.onResolve({ filter: /transport\.js$/ }, () => ({ path: 'transport', namespace: 'test' }));
  builder.onLoad({ filter: /.*/, namespace: 'test' }, () => ({ contents: 'export const mediaAuth=(...args)=>globalThis.testAudioAuth(...args);' }));
} }] });
const { AudioPlayer } = await import('data:text/javascript;base64,' + Buffer.from(built.outputFiles[0].contents).toString('base64'));
const auth = id => ({ token: 'sample', expiresAt: Date.now() + 3600000, file: { id, kind: 'video', size: 100 } });
const element = () => ({ src: '', paused: false, pause() { this.paused = true; }, load() {}, removeAttribute(name) { if (name === 'src') this.src = ''; } });
function requestAuthorization(id) {
  return new Promise(resolve => {
    const event = new Event('message');
    Object.defineProperties(event, { source: { value: worker.controller }, data: { value: { type: 'drive-audio-auth', fileId: id } }, ports: { value: [{ postMessage: resolve }] } });
    worker.dispatchEvent(event);
  });
}

test('prepared successor attaches immediately without replacing or pausing the playing file during preparation', async () => {
  const calls = [];
  globalThis.testAudioAuth = async id => { calls.push(id); return auth(id); };
  const audio = element(), player = new AudioPlayer(audio);
  try {
    await player.load('current');
    const current = audio.src;
    const first = player.prepare('next');
    assert.equal(player.prepare('next'), first, 'coalesce repeated preparation');
    await first;
    assert.equal(audio.src, current);
    assert.equal(audio.paused, false);
    assert.deepEqual(calls, ['current', 'next']);
    assert.equal((await requestAuthorization('current')).token, 'sample');
    const beforeLoad = calls.length;
    const loading = player.load('next');
    assert.equal(audio.src, origin + '__audio/next.mp4', 'attach before awaiting load');
    await loading;
    assert.equal(calls.length, beforeLoad, 'loading a prepared successor does not wait for authorization');
    assert.ok((await requestAuthorization('current')).error, 'previous file credentials released');
    assert.equal((await requestAuthorization('next')).token, 'sample');
  } finally { player.close(); }
  assert.ok((await requestAuthorization('next')).error, 'stop releases prepared and current credentials');
});

test('changing the planned successor cancels stale work and preserves the chosen successor', async () => {
  globalThis.testAudioAuth = async (id, { signal }) => {
    if (id === 'stale') await new Promise((resolve, reject) => signal.addEventListener('abort', () => reject(new DOMException('cancelled', 'AbortError')), { once: true }));
    return auth(id);
  };
  const player = new AudioPlayer(element());
  try {
    const stale = player.prepare('stale');
    await player.prepare('chosen');
    await assert.rejects(stale, { name: 'AbortError' });
    assert.ok((await requestAuthorization('stale')).error);
    assert.equal((await requestAuthorization('chosen')).token, 'sample');
    player.cancelPreparation();
    assert.ok((await requestAuthorization('chosen')).error);
  } finally { player.close(); }
});

test('failed or expired background preparation can recover instead of poisoning later playback', async () => {
  let calls = 0;
  globalThis.testAudioAuth = async id => { if (++calls === 1) throw new TypeError('temporary network error'); return auth(id); };
  const player = new AudioPlayer(element());
  try {
    await assert.rejects(player.prepare('next'), /temporary/);
    await player.prepare('next');
    player.prepared.auth.expiresAt = Date.now() - 1;
    await player.load('next');
    assert.equal(calls, 3);
    assert.equal((await requestAuthorization('next')).token, 'sample');
  } finally { player.close(); }
});

test('prepared files pick up credentials refreshed while another file was playing', async () => {
  let token = 'old-sample';
  globalThis.testAudioAuth = async id => ({ ...auth(id), token });
  const player = new AudioPlayer(element());
  try {
    await player.load('current');
    await player.prepare('next');
    token = 'renewed-sample';
    await player.load('next');
    assert.equal((await requestAuthorization('next')).token, 'renewed-sample');
  } finally { player.close(); }
});
