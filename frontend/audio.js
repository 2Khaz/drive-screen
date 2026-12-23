import { mediaAuth } from './transport.js';

const providers = new Map();
let registrationPromise;
// Wait for the MP4-capable worker rather than an older MP3-only controller.
const workerUrl = new URL('./audio-sw.js?v=2', location.href);

if ('serviceWorker' in navigator) navigator.serviceWorker.addEventListener('message', async event => {
  if (event.source !== navigator.serviceWorker.controller || event.data?.type !== 'drive-audio-auth' || !event.ports[0]) return;
  const provider = providers.get(event.data.fileId);
  try {
    if (!provider) throw new Error('inactive media');
    const value = await provider(event.data.refresh === true);
    event.ports[0].postMessage({ token: value.token, expiresAt: value.expiresAt, size: value.file.size, mime: value.file.kind === 'video' ? 'video/mp4' : 'audio/mpeg' });
  } catch { event.ports[0].postMessage({ error: 'not authorized' }); }
});

async function workerRegistration() {
  if (!('serviceWorker' in navigator)) throw new Error('이 앱 안에서는 오디오 스트리밍을 사용할 수 없습니다. 브라우저로 이어재생을 눌러 Chrome 또는 Safari에서 열어 주세요.');
  if (!registrationPromise) registrationPromise = (async () => {
    const registration = await navigator.serviceWorker.register(workerUrl, { scope: new URL('./', location.href).pathname, updateViaCache: 'none' });
    await new Promise((resolve, reject) => {
      const matching = () => navigator.serviceWorker.controller?.scriptURL === workerUrl.href;
      if (matching()) { resolve(); return; }
      const changed = () => { if (matching()) { cleanup(); resolve(); } };
      const timer = setTimeout(() => { cleanup(); reject(new Error('오디오 연결이 준비되지 않았습니다. 페이지를 새로고침하거나 외부 브라우저로 열어 주세요.')); }, 12000);
      const cleanup = () => { clearTimeout(timer); navigator.serviceWorker.removeEventListener('controllerchange', changed); };
      navigator.serviceWorker.addEventListener('controllerchange', changed);
    });
    return registration;
  })().catch(() => { registrationPromise = undefined; throw new Error('이 앱 안에서는 오디오 스트리밍을 사용할 수 없습니다. 브라우저로 이어재생을 눌러 Chrome 또는 Safari에서 열어 주세요.'); });
  return registrationPromise;
}

export class AudioPlayer {
  constructor(audio) { this.audio = audio; }
  release(state) {
    if (!state) return;
    state.controller.abort();
    if (providers.get(state.id) === state.authorize) providers.delete(state.id);
  }
  close({ preserveElement = false } = {}) {
    this.release(this.prepared); this.prepared = null;
    if (!this.state) return;
    this.release(this.state);
    if (!preserveElement) { this.audio.pause(); this.audio.removeAttribute('src'); this.audio.load(); }
    this.state = null;
  }
  create(id) {
    const state = { id, controller: new AbortController(), auth: null };
    const authorize = async force => {
      if (state.controller.signal.aborted) throw new DOMException('재생이 변경됐습니다.', 'AbortError');
      // MediaAccess shares the latest credential across current and prepared
      // files, including a token refreshed after another file received a 401.
      state.auth = await mediaAuth(id, { force, signal: state.controller.signal });
      state.controller.signal.throwIfAborted();
      return state.auth;
    };
    state.authorize = authorize;
    state.promise = Promise.all([authorize(false), workerRegistration()]).then(([, registration]) => {
      state.controller.signal.throwIfAborted();
      providers.set(id, authorize);
      const extension = state.auth.file.kind === 'video' ? 'mp4' : 'mp3';
      state.url = new URL(`__audio/${encodeURIComponent(id)}.${extension}`, registration.scope).href;
      state.ready = true;
      return state;
    });
    // Cancellation can happen before a caller starts waiting for preparation.
    state.promise.catch(() => { state.failed = true; });
    return state;
  }
  prepare(id) {
    if (this.state?.id === id) return Promise.resolve(this.state);
    const prepared = this.prepared;
    if (prepared?.id === id && !prepared.failed && !prepared.controller.signal.aborted && (!prepared.ready || prepared.auth.expiresAt > Date.now() + 90000)) return prepared.promise;
    this.release(prepared);
    this.prepared = this.create(id);
    return this.prepared.promise;
  }
  cancelPreparation() { this.release(this.prepared); this.prepared = null; }
  async load(id) {
    const prepared = this.prepared?.id === id && !this.prepared.failed && this.prepared.auth?.expiresAt > Date.now() + 60000 ? this.prepared : null;
    if (prepared) this.prepared = null;
    this.close({ preserveElement: true });
    const state = this.state = prepared || this.create(id);
    // A prepared successor is attached in the ended event's turn, before any
    // network or worker-registration wait can release background audio focus.
    if (!state.ready) await state.promise;
    state.controller.signal.throwIfAborted();
    this.audio.src = state.url;
    this.audio.load();
  }
}
