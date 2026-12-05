// Scheduling only: the server still verifies the signed session and allowlist.
export function sessionExpiry(token) {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const data = JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(payload), c => c.charCodeAt(0))));
    return Number.isFinite(data.exp) ? data.exp * 1000 : 0;
  } catch { return 0; }
}
export class SessionRenewal {
  constructor(request, now = () => Date.now()) { this.request = request; this.now = now; }
  async ensure(token) {
    const expires = sessionExpiry(token), now = this.now();
    if (!expires || expires <= now || expires - now > 2 * 3600000) return null;
    if (this.pending?.token === token) return this.pending.promise;
    const pending = { token }; this.pending = pending;
    pending.promise = this.request(token);
    try { return await pending.promise; }
    finally { if (this.pending === pending) this.pending = null; }
  }
}
