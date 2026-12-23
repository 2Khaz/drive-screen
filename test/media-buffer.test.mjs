import test from 'node:test';
import assert from 'node:assert/strict';
import { build } from 'esbuild';

const built = await build({ entryPoints: ['frontend/media.js'], bundle: true, write: false, platform: 'node', format: 'esm', plugins: [{ name: 'isolated-transport', setup(builder) {
  builder.onResolve({ filter: /transport\.js$/ }, () => ({ path: 'transport', namespace: 'test' }));
  builder.onLoad({ filter: /.*/, namespace: 'test' }, () => ({ contents: 'export const mediaAuth=()=>{};export const driveUrl=()=>{};' }));
} }] });
const { DrivePlayer } = await import('data:text/javascript;base64,' + Buffer.from(built.outputFiles[0].contents).toString('base64'));

function teardownFixture() {
  const calls = [];
  const video = {
    removeEventListener: name => calls.push(['unlisten', name]),
    pause: () => calls.push(['pause']),
    removeAttribute: name => calls.push(['remove', name]),
    load: () => calls.push(['load']),
  };
  const state = { controller: new AbortController(), fetchController: new AbortController(), parser: { stop: () => calls.push(['stop']) }, objectUrl: 'blob:qa-old' };
  const player = new DrivePlayer(video, error => { throw error; });
  player.state = state;
  return { player, state, calls };
}

test('source replacement releases the old pipeline without blanking the PiP element', () => {
  const { player, state, calls } = teardownFixture();
  player.close({ preserveElement: true });
  assert.equal(state.controller.signal.aborted, true);
  assert.equal(state.fetchController.signal.aborted, true);
  assert.equal(player.state, null);
  assert.deepEqual(calls, [['stop'], ['unlisten', 'seeking']]);
  player.close();
  assert.equal(calls.length, 2, 'released state is not disposed twice');
});

test('closing playback still clears the media element and cancels its work', () => {
  const { player, state, calls } = teardownFixture();
  player.close();
  assert.equal(state.controller.signal.aborted, true);
  assert.equal(state.fetchController.signal.aborted, true);
  assert.equal(player.state, null);
  assert.deepEqual(calls, [['stop'], ['unlisten', 'seeking'], ['pause'], ['remove', 'src'], ['load']]);
});

function fixture(time = 0, initialStart = 0) {
  const controller = new AbortController();
  let start = initialStart, end = 300;
  const calls = [];
  const buffer = { buffered: { get length() { return end > start ? 1 : 0; }, start: () => start, end: () => end }, remove(a, b) { calls.push(['remove', a, b]); if (a === 0) start = b; else end = a; } };
  const video = { currentTime: time, buffered: buffer.buffered };
  const state = { controller, tracks: [{ buffer, pending: Promise.resolve() }], seek: null, generation: 0, ready: true, offset: 100, auth: { file: { size: 100 } }, targetAhead: 60,
    parser: { flush() {}, stop() { calls.push(['stop']); }, seek(t) { calls.push(['seek', t]); return { offset: 5 }; }, start() { calls.push(['start']); } },
    source: { readyState: 'open', duration: 300, endOfStream() { this.duration = end; controller.abort(); } },
  };
  const player = new DrivePlayer(video, error => { throw error; });
  player.update = async (s, b, action) => action();
  return { player, state, calls, buffer };
}

test('end of file preserves unplayed future samples and the full duration', async () => {
  const { player, state, calls } = fixture();
  await player.pump(state, 'sample');
  assert.equal(state.source.duration, 300);
  assert.deepEqual(calls, []);
});

test('played history can be evicted without cutting off the remaining video', async () => {
  const { player, state, calls, buffer } = fixture(50);
  await player.pump(state, 'sample');
  assert.deepEqual(calls, [['remove', 0, 40]]);
  assert.equal(buffer.buffered.end(0), 300);
  assert.equal(state.source.duration, 300);
});

test('unbuffered seek discards stale future ranges before resetting the parser cursor', async () => {
  const { player, state, calls } = fixture(20, 200);
  state.seek = 20;
  player.read = async (s, id, offset) => { calls.push(['read', offset]); s.controller.abort(); };
  await player.pump(state, 'sample');
  assert.deepEqual(calls.slice(0, 4), [['stop'], ['remove', 110, Infinity], ['seek', 20], ['start']]);
  assert.ok(calls.some(call => call[0] === 'read' && call[1] === 5));
});
