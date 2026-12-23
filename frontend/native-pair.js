const key = 'drive-screen-native-pair';
export function parseNativePair(ticket, challenge) {
  return /^[\w-]{43}$/.test(ticket || '') && /^[\w-]{43}$/.test(challenge || '') ? { ticket, challenge } : null;
}
export function captureNativePair() {
  const params = new URLSearchParams(location.hash.slice(1));
  if (!params.has('native')) return;
  const value = parseNativePair(params.get('native'), params.get('challenge'));
  if (value) sessionStorage.setItem(key, JSON.stringify({ ...value, expires: Date.now() + 10 * 60000 }));
  else sessionStorage.removeItem(key);
  params.delete('native'); params.delete('challenge');
  history.replaceState(null, '', location.pathname + location.search + (params.size ? '#' + params : ''));
}
export function nativePair() {
  try {
    const saved = JSON.parse(sessionStorage.getItem(key));
    return saved?.expires > Date.now() ? parseNativePair(saved.ticket, saved.challenge) : null;
  } catch { return null; }
}
export function clearNativePair() { sessionStorage.removeItem(key); }
