import { parseResume, playbackLink } from './handoff.js';
import { MediaAccess } from './media-access.js';
import { request } from './request.js';
import { SessionRenewal } from './session-renewal.js';
import { captureNativePair } from './native-pair.js';

const storageKey = 'drive-screen-session';
let config;
let sdk;
let session = sessionStorage.getItem(storageKey) || '';
const embedded = window.parent !== window || /^\d+\.discordsays\.com$/.test(location.hostname);
const resumeKey = 'drive-screen-resume';
const mediaAccess = new MediaAccess((id, signal, force) => api(`media-auth/${id}${force ? '?refresh=1' : ''}`, { signal }));
const sessionRenewal = new SessionRenewal(async () => (await api('session/renew', { method: 'POST' })).session);
export async function ensureSession() {
  if (!session) return;
  const expected = session;
  const renewed = await sessionRenewal.ensure(expected);
  if (renewed && session === expected) { session = renewed; sessionStorage.setItem(storageKey, renewed); }
}
export const mediaAuth = async (id, options) => { await ensureSession(); return mediaAccess.get(id, options); };
export const setMediaFiles = files => mediaAccess.setFiles(files);

export async function bootstrap() {
  const value = await api('bootstrap');
  mediaAccess.seed(value.files, value.mediaAccess);
  return value;
}

export async function api(path, { method = 'GET', data, responseType, signal } = {}) {
  if (!['session/renew', 'discord-login', 'auth/redeem'].includes(path)) await ensureSession();
  const sentSession = session;
  const base = embedded ? `${location.origin}/api` : config.apiBase.replace(/\/$/, '') + '/api';
  return request(`${base}/${path}`, {
    method, credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer', signal,
    headers: { ...(sentSession ? { authorization: `Bearer ${sentSession}` } : {}), ...(data === undefined ? {} : { 'content-type': 'application/json' }) },
    ...(data === undefined ? {} : { body: JSON.stringify(data) }),
  }, async response => {
    if (response.status === 204) return;
    if (response.ok && responseType === 'blob') return response.blob();
    let payload;
    try { payload = await response.json(); }
    catch (error) {
      if (error instanceof TypeError || error.name === 'AbortError') throw error;
      if (response.ok) throw new Error('서버 응답을 읽지 못했습니다. 다시 시도해 주세요.');
      payload = {};
    }
    if (!response.ok) {
      if (response.status === 401 && session === sentSession) { session = ''; mediaAccess.clear(); sessionStorage.removeItem(storageKey); document.getElementById('login').hidden = embedded; }
      const error = new Error(payload.error || `요청이 실패했습니다 (${response.status}).`);
      error.status = response.status;
      error.retryable = response.status === 429 || response.status >= 500;
      throw error;
    }
    return payload;
  });
}

function saveSession(value) { mediaAccess.clear(); session = value; sessionStorage.setItem(storageKey, value); }
function base64url(bytes) { return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); }

export async function startLogin() {
  const verifier = base64url(crypto.getRandomValues(new Uint8Array(32)));
  const challenge = base64url(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier))));
  sessionStorage.setItem('drive-screen-verifier', verifier);
  location.assign(`${config.apiBase.replace(/\/$/, '')}/auth/start?challenge=${challenge}`);
}

export function capturePlaybackResume() {
  const incoming = new URLSearchParams(location.hash.slice(1));
  if (incoming.has('resume')) {
    const resume = parseResume(incoming.get('resume'));
    if (resume) sessionStorage.setItem(resumeKey, JSON.stringify({ resume, expires: Date.now() + 15 * 60000 }));
    else sessionStorage.removeItem(resumeKey);
    incoming.delete('resume');
    history.replaceState(null, '', location.pathname + location.search + (incoming.size ? `#${incoming}` : ''));
    return true;
  }
  return false;
}

export async function connect() {
  captureNativePair();
  capturePlaybackResume();
  const inline = document.getElementById('player-config');
  if (inline) config = JSON.parse(inline.textContent);
  else {
    const response = await fetch(new URL('./config.json', location.href), { cache: 'no-store' });
    if (!response.ok) throw new Error('플레이어 설정을 가져오지 못했습니다.');
    config = await response.json();
  }
  if (!config.apiBase || !config.discordClientId) return 'pending';
  if (embedded) {
    const { DiscordSDK } = await import('@discord/embedded-app-sdk');
    sdk = new DiscordSDK(config.discordClientId);
    await sdk.ready();
    const { code } = await sdk.commands.authorize({ client_id: config.discordClientId, response_type: 'code', state: '', prompt: 'none', scope: ['identify'] });
    const login = await api('discord-login', { method: 'POST', data: { code } });
    saveSession(login.session);
    if (!await sdk.commands.authenticate({ access_token: login.accessToken })) throw new Error('Discord 인증을 완료하지 못했습니다.');
  } else {
    document.getElementById('login').hidden = false;
    const fragment = new URLSearchParams(location.hash.slice(1));
    const ticket = fragment.get('ticket');
    const authError = fragment.get('auth_error');
    if (ticket || authError) history.replaceState(null, '', location.pathname + location.search);
    if (authError) throw new Error(authError === 'denied' ? '이 Discord 계정에는 시청 권한이 없습니다.' : '로그인을 완료하지 못했습니다. 다시 시도해 주세요.');
    if (ticket) {
      const verifier = sessionStorage.getItem('drive-screen-verifier');
      sessionStorage.removeItem('drive-screen-verifier');
      const login = await api('auth/redeem', { method: 'POST', data: { ticket, verifier } });
      saveSession(login.session);
    }
    if (!session) { document.getElementById('login').hidden = false; return false; }
  }
  return true;
}

export function driveUrl(id) {
  const base = embedded ? `${location.origin}/gdrive` : 'https://www.googleapis.com';
  return `${base}/drive/v3/files/${encodeURIComponent(id)}?alt=media`;
}

export async function openInBrowser(resume) {
  const url = playbackLink('https://2khaz.github.io/drive-screen/', resume);
  if (sdk) {
    const result = await sdk.commands.openExternalLink({ url });
    if (result.opened === false) throw new Error('브라우저 열기가 취소됐습니다. 아래 플레이어 주소를 Chrome 또는 Safari에서 열어 주세요.');
  }
  else window.open(url, '_blank', 'noopener,noreferrer');
}

export const isDiscordActivity = embedded;

export function takePlaybackResume() {
  const text = sessionStorage.getItem(resumeKey);
  sessionStorage.removeItem(resumeKey);
  try {
    const saved = JSON.parse(text);
    return saved?.expires > Date.now() ? parseResume(JSON.stringify(saved.resume)) : null;
  } catch { return null; }
}
