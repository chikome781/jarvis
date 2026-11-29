/**
 * Server-side Persian text-to-speech (v3.0).
 *
 * Most Android phones (Samsung included) ship no Persian TTS voice, so the
 * phone falls back to this endpoint. It uses Gemini's native TTS models with
 * the same key as the planner, and returns a standard 16-bit mono WAV.
 *
 * Models are tried in order (GEMINI_TTS_MODELS, comma separated) because the
 * key's access to preview TTS models changes over time.
 */
import { fetchWithTimeout, providerError } from './providers/gemini.js';

const ENDPOINT = 'https://generativelanguage.googleapis.com/v1beta/models';
export const DEFAULT_TTS_MODELS = 'gemini-3.8-flash-tts,gemini-2.5-flash-preview-tts,gemini-3.1-flash-tts-preview';
export const TTS_VOICES = ['Kore', 'Puck', 'Charon', 'Fenrir', 'Aoede', 'Leda', 'Orus', 'Zephyr', 'Algenib', 'Iapetus', 'Sadaltager', 'Achird'];
export const MAX_TTS_CHARS = 800;

export function ttsModels() {
  return (process.env.GEMINI_TTS_MODELS || DEFAULT_TTS_MODELS).split(',').map((s) => s.trim()).filter(Boolean);
}

export function pickVoice(v) {
  const want = String(v || '').trim().toLowerCase();
  return TTS_VOICES.find((n) => n.toLowerCase() === want) || process.env.GEMINI_TTS_VOICE || 'Charon';
}

/** Wraps raw little-endian PCM16 mono in a WAV container. */
export function pcmToWav(pcm, sampleRate = 24000, channels = 1) {
  const header = Buffer.alloc(44);
  const byteRate = sampleRate * channels * 2;
  header.write('RIFF', 0);
  header.writeUInt32LE(36 + pcm.length, 4);
  header.write('WAVE', 8);
  header.write('fmt ', 12);
  header.writeUInt32LE(16, 16);
  header.writeUInt16LE(1, 20);
  header.writeUInt16LE(channels, 22);
  header.writeUInt32LE(sampleRate, 24);
  header.writeUInt32LE(byteRate, 28);
  header.writeUInt16LE(channels * 2, 32);
  header.writeUInt16LE(16, 34);
  header.write('data', 36);
  header.writeUInt32LE(pcm.length, 40);
  return Buffer.concat([header, pcm]);
}

export function rateFromMime(mime) {
  const m = /rate=(\d+)/.exec(String(mime || ''));
  return m ? Number(m[1]) : 24000;
}

/** Returns { wav: Buffer, model, voice, sampleRate }. Throws coded errors. */
export async function synthesize({ text, voice, apiKey, locale = 'fa-IR', timeoutMs = 30000, model: only = null }) {
  const key = apiKey || process.env.GEMINI_API_KEY;
  if (!key) throw Object.assign(new Error('No Gemini key for TTS'), { code: 'no_key' });
  const base = process.env.GEMINI_ENDPOINT_OVERRIDE || ENDPOINT;
  const voiceName = pickVoice(voice);
  const style = String(locale).startsWith('fa')
    ? 'Read this aloud in natural, warm, conversational Persian (Farsi), at a normal pace:'
    : 'Read this aloud in a natural, warm, conversational voice:';
  const body = {
    contents: [{ role: 'user', parts: [{ text: `${style}\n${text}` }] }],
    generationConfig: {
      responseModalities: ['AUDIO'],
      speechConfig: { voiceConfig: { prebuiltVoiceConfig: { voiceName } } },
    },
  };

  let lastErr = null;
  const models = only && /^gemini-[\w.-]*tts[\w.-]*$/.test(only) ? [only] : ttsModels();
  for (const model of models) {
    const res = await fetchWithTimeout(`${base}/${encodeURIComponent(model)}:generateContent`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'x-goog-api-key': key },
      body: JSON.stringify(body),
    }, timeoutMs);
    const data = await res.json().catch(() => ({}));
    if (!res.ok) { lastErr = providerError('gemini-tts', res.status, data); continue; }
    const part = data?.candidates?.[0]?.content?.parts?.find((p) => p.inlineData || p.inline_data);
    const inline = part?.inlineData || part?.inline_data;
    if (!inline?.data) { lastErr = Object.assign(new Error(`${model}: no audio in response`), { code: 'empty_response' }); continue; }
    const mime = inline.mimeType || inline.mime_type || '';
    const raw = Buffer.from(inline.data, 'base64');
    if (/wav/i.test(mime)) return { wav: raw, model, voice: voiceName, sampleRate: 0 };
    const sampleRate = rateFromMime(mime);
    return { wav: pcmToWav(raw, sampleRate), model, voice: voiceName, sampleRate };
  }
  throw lastErr || Object.assign(new Error('No TTS model configured'), { code: 'provider_error' });
}
