/**
 * Kaggle Model Proxy (v3.2): the server's AI runs on the owner's Kaggle AI
 * quota instead of a paid Gemini key. KAGGLE_API_TOKEN (the owner's Kaggle
 * API token) mints a short-lived proxy token (about 2 h); the proxy speaks the
 * Gemini REST API under <baseUri>/genai/v1beta/models, so the existing Gemini
 * code path is reused unchanged.
 */
const MINT_URL = process.env.KAGGLE_MINT_URL_OVERRIDE || 'https://api.kaggle.com/v1/models.ModelProxyApiService/CreateDefaultModelProxyToken'; // override is for local tests only
let cache = null;
let inflight = null;

export function kaggleEnabled() {
  return Boolean(process.env.KAGGLE_API_TOKEN && process.env.KAGGLE_API_TOKEN.trim());
}

async function mint() {
  const r = await fetch(MINT_URL, {
    method: 'POST',
    headers: { Authorization: `Bearer ${process.env.KAGGLE_API_TOKEN.trim()}`, 'Content-Type': 'application/json' },
    body: '{}',
  });
  const d = await r.json().catch(() => ({}));
  if (!r.ok || !d.token || !d.baseUri) {
    const err = new Error(`Kaggle proxy token failed (HTTP ${r.status})`);
    err.code = r.status === 401 || r.status === 403 ? 'auth' : 'provider_error';
    throw err;
  }
  const exp = Date.parse(d.expiryTime) || Date.now() + 60 * 60 * 1000;
  const root = d.baseUri.replace(/\/+$/, '');
  return { key: d.token, base: `${root}/genai/v1beta/models`, openaiBase: `${root}/openapi`, exp };
}

/** { key, base } for Gemini-format calls through the Kaggle proxy. */
export async function kaggleGemini({ fresh = false } = {}) {
  if (!fresh && cache && cache.exp - Date.now() > 10 * 60 * 1000) return cache;
  if (!inflight) inflight = mint().then((c) => { cache = c; return c; }).finally(() => { inflight = null; });
  return inflight;
}

export function resetKaggleCache() { cache = null; }

/** Same token; openaiBase is the OpenAI-compatible endpoint (Claude, GPT). */
export const kaggleProxy = kaggleGemini;
