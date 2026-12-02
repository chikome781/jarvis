/**
 * v3.1 — server-side speech recognition with Gemini.
 *
 * The phone records 16 kHz mono PCM itself (AudioRecord + silence end-pointing)
 * and sends a WAV here, because Samsung's / Google's on-device recognizer
 * turned Erfan's Persian into English garbage ("far see so at school").
 * Gemini hears Persian well, keeps English app names as they are, and can
 * transcribe AND answer in one call (converse with audio), which saves a
 * round trip.
 */
import { conversePrompt, normalizeSessionState } from './converse.js';

export const MAX_AUDIO_B64 = 3_000_000; // ~2.2 MB of WAV ≈ 70 s at 16 kHz mono
const AUDIO_MIMES = new Set(['audio/wav', 'audio/x-wav', 'audio/wave', 'audio/l16', 'audio/pcm', 'audio/ogg', 'audio/webm', 'audio/mp4', 'audio/aac', 'audio/flac', 'audio/mpeg', 'audio/3gpp', 'audio/amr']);

/** Validates { audio, audioMime } from a request body. Returns { audio, mime } or { error }. */
export function readAudio(body) {
  const audio = typeof body?.audio === 'string' ? body.audio.replace(/^data:[^,]*,/, '').trim() : '';
  if (!audio) return { audio: null };
  if (audio.length > MAX_AUDIO_B64) return { error: 'audio_too_long', status: 413 };
  if (audio.length < 200 || !/^[A-Za-z0-9+/=\s]+$/.test(audio.slice(0, 400))) return { error: 'bad_audio', status: 400 };
  let mime = typeof body.audioMime === 'string' ? body.audioMime.toLowerCase().split(';')[0].trim() : 'audio/wav';
  if (!AUDIO_MIMES.has(mime)) mime = 'audio/wav';
  if (mime === 'audio/x-wav' || mime === 'audio/wave') mime = 'audio/wav';
  return { audio, mime };
}

const HEARING_RULES = `## Listening (the attached audio is the user speaking into his phone)
- The speaker is Iranian. Most of the time he speaks colloquial Persian (Farsi), sometimes English, often Persian with English words mixed in (app names like Instagram, Telegram, WhatsApp, Snapp, YouTube; words like "Hey Jarvis", "OK", "setting").
- Transcribe EXACTLY what he said, in the script of the language spoken: Persian words in Persian script (never Finglish/transliteration, never translated to English), English words in Latin script. Persian digits or Latin digits are both fine.
- Do NOT translate. Do NOT guess English words for Persian sounds ("far see" is «فارسی», not English).
- Background noise, hiss, music, TV, coughs, breathing, or silence with no clear speech → transcript is "" (empty). NEVER invent a plausible sentence: if you cannot clearly hear words, the transcript is "".
- If he only said "Hey Jarvis" / «جارویس» with nothing else, the transcript is just that.`;

export function sttPrompt() {
  return `You are a precise speech-to-text engine for a Persian-speaking user.
${HEARING_RULES}

Answer with JSON only: {"transcript": string, "lang": "fa" | "en" | "mixed" | ""}`;
}

export function sttSchema() {
  return {
    type: 'object',
    properties: {
      transcript: { type: 'string' },
      lang: { type: 'string', description: 'fa, en or mixed; empty when there is no speech' },
    },
    required: ['transcript'],
  };
}

/** System prompt for "hear + answer" in one call. */
export function converseAudioPrompt(opts = {}) {
  const base = conversePrompt(opts).replace(/\nAnswer with JSON only:[\s\S]*$/, '');
  return `${base}

${HEARING_RULES}
- First write the transcript, THEN decide and answer as Jarvis based on that transcript.
- If the transcript is empty (no clear speech), set reply_text to "" and intent to "chat".

Answer with JSON only: {"transcript": string, "lang": "fa"|"en"|"mixed"|"", "reply_text": string, "intent": "chat"|"task", "task_goal": string, "end_conversation": boolean}`;
}

export function converseAudioUser({ history = [], sessionState = null }) {
  const recent = Array.isArray(history) ? history.slice(-6) : [];
  const state = normalizeSessionState(sessionState, history);
  const parts = ['## Session state', JSON.stringify(state), ''];
  if (recent.length) {
    parts.push('## Conversation so far');
    for (const t of recent) parts.push(`${t.role === 'user' ? 'User' : 'Jarvis'}: ${t.content}`);
    parts.push('');
  }
  parts.push('## The user just said (attached audio). Transcribe it, then answer as Jarvis.');
  return parts.join('\n');
}

/** Cleans a transcript; returns "" for obvious non-speech. */
export function cleanTranscript(t) {
  let s = String(t || '').replace(/\s+/g, ' ').trim();
  s = s.replace(/^["«“]+|["»”]+$/g, '').trim();
  if (/^\[?(silence|noise|music|inaudible|no speech|unintelligible|سکوت|نامفهوم)\]?\.?$/i.test(s)) return '';
  if (/^[.\s…،,!?؟-]*$/.test(s)) return '';
  return s.slice(0, 2000);
}

export function normLang(l, transcript = '') {
  if (['fa', 'en', 'mixed'].includes(l)) return l;
  if (!transcript) return '';
  return /[\u0600-\u06FF]/.test(transcript) ? 'fa' : 'en';
}

/**
 * Cheap server-side voice-activity check for 16-bit PCM WAV, so pure noise
 * never reaches the model (flash-lite will happily "hear" a sentence in hiss).
 * Returns { checked, speechMs, peakRms }. Non-PCM audio is not checked.
 */
export function speechActivity(b64) {
  let buf;
  try { buf = Buffer.from(b64, 'base64'); } catch { return { checked: false }; }
  if (buf.length < 64 || buf.toString('ascii', 0, 4) !== 'RIFF' || buf.toString('ascii', 8, 12) !== 'WAVE') return { checked: false };
  // Walk chunks to find fmt and data.
  let off = 12; let fmt = null; let data = null;
  while (off + 8 <= buf.length) {
    const id = buf.toString('ascii', off, off + 4);
    const size = buf.readUInt32LE(off + 4);
    if (id === 'fmt ') fmt = { format: buf.readUInt16LE(off + 8), channels: buf.readUInt16LE(off + 10), rate: buf.readUInt32LE(off + 12), bits: buf.readUInt16LE(off + 22) };
    if (id === 'data') { data = buf.subarray(off + 8, Math.min(buf.length, off + 8 + size)); break; }
    off += 8 + size + (size % 2);
  }
  if (!fmt || !data || fmt.format !== 1 || fmt.bits !== 16 || !fmt.rate) return { checked: false };
  const frame = Math.max(1, Math.round(fmt.rate * 0.02)) * fmt.channels; // 20 ms
  const rms = [];
  for (let i = 0; i + frame * 2 <= data.length; i += frame * 2) {
    let sum = 0;
    for (let k = 0; k < frame; k++) { const v = data.readInt16LE(i + k * 2); sum += v * v; }
    rms.push(Math.sqrt(sum / frame));
  }
  if (!rms.length) return { checked: true, speechMs: 0, peakRms: 0 };
  const sorted = [...rms].sort((a, b) => a - b);
  const floor = sorted[Math.floor(sorted.length * 0.2)];
  // v3.3: aligned with the phone's end-pointer (Endpointer: 180 RMS, 2.8x floor).
  // 350 threw away quiet speech the A15 had already recorded ("it didn't hear me").
  const thr = Math.max(Number(process.env.VAD_MIN_RMS || 160), floor * 2.8);
  const speechFrames = rms.filter((r) => r > thr).length;
  return { checked: true, speechMs: speechFrames * 20, peakRms: Math.round(sorted[sorted.length - 1]), floor: Math.round(floor) };
}

/** True when the WAV clearly has no speech in it (≥ 200 ms of voiced frames needed). */
export function isSilent(b64) {
  const a = speechActivity(b64);
  return a.checked && a.speechMs < Number(process.env.VAD_MIN_SPEECH_MS || 200);
}
