import crypto from 'node:crypto';

/**
 * Device authentication — fail-closed.
 *
 * If JARVIS_DEVICE_TOKEN is not set the server refuses to serve at all
 * (500 misconfigured). It never falls open, which was the v3 bug.
 *
 * The comparison is constant-time so a wrong token cannot be discovered by
 * timing. Multiple tokens are supported (comma separated) so a device can be
 * revoked without breaking the others.
 */

export function configuredTokens() {
  const raw = process.env.JARVIS_DEVICE_TOKEN || '';
  return raw.split(',').map((t) => t.trim()).filter(Boolean);
}

export function isAuthConfigured() {
  return configuredTokens().length > 0;
}

function safeEqual(a, b) {
  const ab = Buffer.from(String(a));
  const bb = Buffer.from(String(b));
  if (ab.length !== bb.length) {
    // Still do a comparison of equal length so the timing does not leak length.
    crypto.timingSafeEqual(ab, ab);
    return false;
  }
  return crypto.timingSafeEqual(ab, bb);
}

/**
 * @returns {{ ok: true, tokenId: string } | { ok: false, status: number, error: string }}
 */
export function authenticate(req) {
  const tokens = configuredTokens();
  if (tokens.length === 0) {
    return { ok: false, status: 500, error: 'server_misconfigured' };
  }

  const header = req.headers?.authorization || req.headers?.Authorization || '';
  const match = /^Bearer\s+(.+)$/i.exec(String(header).trim());
  if (!match) return { ok: false, status: 401, error: 'missing_token' };

  const presented = match[1].trim();
  let ok = false;
  let tokenId = '';
  for (const token of tokens) {
    if (safeEqual(presented, token)) {
      ok = true;
      // A stable, non-reversible id for logs and rate limiting.
      tokenId = crypto.createHash('sha256').update(token).digest('hex').slice(0, 12);
    }
  }
  return ok ? { ok: true, tokenId } : { ok: false, status: 401, error: 'bad_token' };
}
