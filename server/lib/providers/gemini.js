/**
 * Gemini provider — native structured output via responseSchema.
 * This is the most reliable of the three because the schema is enforced by
 * the API, not by the prompt.
 */

const ENDPOINT = 'https://generativelanguage.googleapis.com/v1beta/models';
import { kaggleEnabled, kaggleGemini, resetKaggleCache } from '../kaggle.js';

/**
 * Gemini's responseSchema is a restricted subset of JSON Schema. It rejects
 * `additionalProperties` outright (verified against the live API: "Unknown
 * name additionalProperties at generation_config.response_schema"). This
 * strips the keys Gemini does not accept, recursively, so the same schema
 * object can be shared with OpenAI.
 */
const GEMINI_UNSUPPORTED = new Set(['additionalProperties', '$schema', 'definitions', '$defs']);

export function toGeminiSchema(node, key) {
  if (Array.isArray(node)) return node.map((n) => toGeminiSchema(n));
  if (!node || typeof node !== 'object') return node;
  // Gemini rejects a large flat params object ("too many states"), so params
  // travel as a JSON string and are decoded again in decodeParams().
  if (key === 'params' && node.type === 'object') {
    return { type: 'string', description: 'The action parameters as a JSON object string, e.g. {"app":"Instagram"}. Use {} when none.' };
  }
  const out = {};
  for (const [k, v] of Object.entries(node)) {
    if (GEMINI_UNSUPPORTED.has(k)) continue;
    if (k === 'properties' && v && typeof v === 'object') {
      out[k] = Object.fromEntries(Object.entries(v).map(([pk, pv]) => [pk, toGeminiSchema(pv, pk)]));
    } else {
      out[k] = toGeminiSchema(v);
    }
  }
  return out;
}

/** Turns params strings produced under toGeminiSchema back into objects. */
export function decodeParams(json) {
  const fix = (step) => {
    if (step && typeof step.params === 'string') {
      try { step.params = JSON.parse(step.params || '{}'); } catch { step.params = {}; }
    }
  };
  if (json && Array.isArray(json.steps)) json.steps.forEach(fix);
  if (json && json.step) fix(json.step);
  return json;
}

export const geminiProvider = {
  name: 'gemini',

  async generatePlan({ system, user, schema, image, apiKey, model: modelOverride, timeoutMs = 45000, signal, temperature = 0.2, maxOutputTokens = 2048 }) {
    let key = apiKey || process.env.GEMINI_API_KEY;
    let viaKaggle = false;
    let kaggleBase = null;
    if (!key && kaggleEnabled()) {
      const kg = await kaggleGemini();
      key = kg.key; kaggleBase = kg.base; viaKaggle = true;
    }
    if (!key) throw Object.assign(new Error('No Gemini key: set it in the app settings or GEMINI_API_KEY'), { code: 'no_key' });

    const model = modelOverride || process.env.GEMINI_MODEL || 'gemini-3.1-flash-lite';
    const userParts = [{ text: user }];
    if (image && image.data) userParts.push({ inline_data: { mime_type: image.mime || 'image/jpeg', data: image.data } });
    // GEMINI_ENDPOINT_OVERRIDE exists so the test suite can point at a local
    // server that impersonates the API. It is never set in production.
    const base = kaggleBase || process.env.GEMINI_ENDPOINT_OVERRIDE || ENDPOINT;

    const body = {
      systemInstruction: { parts: [{ text: system }] },
      contents: [{ role: 'user', parts: userParts }],
      generationConfig: {
        temperature,
        maxOutputTokens,
        responseMimeType: 'application/json',
        // Gemini 3 thinks by default; for a voice assistant that costs seconds and can eat
        // the whole output budget (MAX_TOKENS). Keep it minimal unless overridden.
        ...(/^gemini-3/.test(model) && process.env.GEMINI_THINKING !== 'default'
          ? { thinkingConfig: { thinkingLevel: process.env.GEMINI_THINKING || 'minimal' } } : {}),
        ...(schema ? { responseSchema: toGeminiSchema(schema) } : {}),
      },
      safetySettings: [
        { category: 'HARM_CATEGORY_HARASSMENT', threshold: 'BLOCK_ONLY_HIGH' },
        { category: 'HARM_CATEGORY_HATE_SPEECH', threshold: 'BLOCK_ONLY_HIGH' },
        { category: 'HARM_CATEGORY_SEXUALLY_EXPLICIT', threshold: 'BLOCK_ONLY_HIGH' },
        { category: 'HARM_CATEGORY_DANGEROUS_CONTENT', threshold: 'BLOCK_ONLY_HIGH' },
      ],
    };

    // Busy models (503 "high demand") and quota spikes (429) are common;
    // retry once, then walk down a fallback list so the user is never stuck.
    const fallbacks = (process.env.GEMINI_FALLBACK_MODELS || 'gemini-flash-latest,gemini-3.8-flash')
      .split(',').map((m) => m.trim()).filter((m) => m && m !== model);
    const candidates = [model, model, ...fallbacks];
    let data = {};
    let usedModel = model;
    let lastErr = null;
    for (let i = 0; i < candidates.length; i++) {
      usedModel = candidates[i];
      const u = `${base}/${encodeURIComponent(usedModel)}:generateContent`;
      const res = await fetchWithTimeout(u, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'x-goog-api-key': key },
        body: JSON.stringify(body),
      }, timeoutMs, signal);
      data = await res.json().catch(() => ({}));
      if (res.ok) { lastErr = null; break; }
      if (viaKaggle && (res.status === 401 || res.status === 403) && i === 0) {
        resetKaggleCache();
        key = (await kaggleGemini({ fresh: true })).key;
        continue;
      }
      lastErr = providerError('gemini', res.status, data);
      const busy = res.status === 503 || res.status === 429 || res.status === 500
        || /no longer available|not found/i.test(data?.error?.message || '');
      if (!busy || i === candidates.length - 1) throw lastErr;
      if (i === 0) await new Promise((r) => setTimeout(r, 800));
    }
    if (lastErr) throw lastErr;

    const candidate = data?.candidates?.[0];
    const text = candidate?.content?.parts?.map((p) => p.text || '').join('') || '';
    if (!text) {
      throw Object.assign(new Error('Gemini returned an empty response'), {
        code: 'empty_response',
        finishReason: candidate?.finishReason,
      });
    }

    return {
      json: decodeParams(parseJsonOrExplain(text, candidate?.finishReason)),
      usage: data?.usageMetadata || {},
      finishReason: candidate?.finishReason || 'STOP',
      model: usedModel,
    };
  },
};

function parseJsonOrExplain(text, finishReason) {
  try {
    return parseJson(text);
  } catch (err) {
    err.message += ` finishReason=${finishReason || '?'}`;
    throw err;
  }
}

export function parseJson(text) {
  const trimmed = String(text).trim();
  try {
    return JSON.parse(trimmed);
  } catch {
    // Models occasionally wrap JSON in a fence despite instructions.
    const fenced = trimmed.match(/```(?:json)?\s*([\s\S]*?)```/);
    if (fenced) return JSON.parse(fenced[1].trim());
    const first = trimmed.indexOf('{');
    const last = trimmed.lastIndexOf('}');
    if (first >= 0 && last > first) return JSON.parse(trimmed.slice(first, last + 1));
    throw Object.assign(new Error(`Model did not return valid JSON (${trimmed.length} chars, ends: …${trimmed.slice(-60)})`), { code: 'bad_json', raw: trimmed.slice(0, 8000) });
  }
}

export async function fetchWithTimeout(url, init, timeoutMs, outerSignal) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  const onAbort = () => controller.abort();
  if (outerSignal) outerSignal.addEventListener('abort', onAbort, { once: true });
  try {
    return await fetch(url, { ...init, signal: controller.signal });
  } catch (err) {
    if (err.name === 'AbortError') {
      throw Object.assign(new Error(`Model call timed out after ${timeoutMs} ms`), { code: 'timeout' });
    }
    throw Object.assign(new Error(`Network error calling the model: ${err.message}`), { code: 'network' });
  } finally {
    clearTimeout(timer);
    if (outerSignal) outerSignal.removeEventListener('abort', onAbort);
  }
}

export function providerError(provider, status, data) {
  const detail = data?.error?.message || data?.message || `HTTP ${status}`;
  const code = status === 429 ? 'rate_limited' : status === 401 || status === 403 ? 'bad_key' : 'provider_error';
  return Object.assign(new Error(`${provider}: ${detail}`), { code, status });
}
