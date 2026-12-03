import { test, beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { handleConverse, handleTts, handleHealth } from '../lib/handler.js';
import { _resetMemoryLimiter } from '../lib/ratelimit.js';
import { detectGoodbye, validateConverse, stripForSpeech, converseSchema, conversePrompt } from '../lib/converse.js';
import { pcmToWav, rateFromMime, pickVoice } from '../lib/tts.js';
import { toGeminiSchema } from '../lib/providers/gemini.js';

const TOKEN = 'converse-token';
const auth = { authorization: `Bearer ${TOKEN}` };

function makeRes() {
  return {
    statusCode: 0, headers: {}, chunks: [],
    setHeader(k, v) { this.headers[k.toLowerCase()] = v; },
    end(c) { if (c) this.chunks.push(Buffer.isBuffer(c) ? c : Buffer.from(c)); },
    get raw() { return Buffer.concat(this.chunks); },
    json() { return JSON.parse(this.raw.toString('utf8') || '{}'); },
  };
}
const req = (body, headers = auth, method = 'POST', url = '/') => ({ method, headers, body, url });

let fake; let received = []; let reply = () => ({});
async function startFake() {
  if (fake) await new Promise((r) => fake.close(r));
  fake = http.createServer((rq, rs) => {
    let b = ''; rq.on('data', (c) => { b += c; });
    rq.on('end', () => {
      const parsed = b ? JSON.parse(b) : {};
      received.push({ url: rq.url, body: parsed });
      const { status = 200, data } = reply(rq.url, parsed);
      rs.statusCode = status; rs.setHeader('Content-Type', 'application/json'); rs.end(JSON.stringify(data));
    });
  });
  await new Promise((r) => fake.listen(0, '127.0.0.1', r));
  process.env.GEMINI_ENDPOINT_OVERRIDE = `http://127.0.0.1:${fake.address().port}/models`;
}
const gem = (obj) => ({ data: { candidates: [{ content: { parts: [{ text: JSON.stringify(obj) }] }, finishReason: 'STOP' }] } });

beforeEach(async () => {
  process.env.JARVIS_DEVICE_TOKEN = TOKEN;
  process.env.AI_PROVIDER = 'gemini';
  process.env.GEMINI_API_KEY = 'test-key-123456';
  process.env.RATE_LIMIT_PER_MIN = '100';
  delete process.env.GEMINI_TTS_MODELS;
  _resetMemoryLimiter();
  received = [];
  await startFake();
});
after(async () => { if (fake) await new Promise((r) => fake.close(r)); delete process.env.GEMINI_ENDPOINT_OVERRIDE; });

// ---------------------------------------------------------------- pure units
test('goodbye detection: bare goodbyes yes, messages containing goodbye no', () => {
  for (const u of ['خدافظ', 'خداحافظ', 'خدا حافظ', 'باشه خداحافظ', 'مرسی، خدافظ!', 'bye', 'شب بخیر', 'دیگه کاری ندارم']) assert.equal(detectGoodbye(u), true, u);
  for (const u of ['', 'سلام', 'به مامان بگو خداحافظ', 'یه پیام بفرست به علی که خدافظ', 'ساعت چنده', 'فعلا صبر کن']) assert.equal(detectGoodbye(u), false, u);
});

test('validateConverse normalises and never throws', () => {
  assert.deepEqual(validateConverse(null).intent, 'chat');
  const t = validateConverse({ reply_text: 'باشه', intent: 'task', task_goal: '' }, 'الارم ساعت ۷');
  assert.equal(t.task_goal, 'الارم ساعت ۷');
  const g = validateConverse({ reply_text: 'خدانگهدار', intent: 'task', task_goal: 'x', end_conversation: true });
  assert.equal(g.intent, 'chat'); assert.equal(g.task_goal, ''); assert.equal(g.end_conversation, true);
  const c = validateConverse({ reply_text: '**سلام** 😀', intent: 'chat', task_goal: 'zzz' });
  assert.equal(c.reply_text, 'سلام'); assert.equal(c.task_goal, '');
  assert.ok(validateConverse({ intent: 'weird' }).reply_text.length > 0);
});

test('stripForSpeech removes markdown, links and emoji', () => {
  assert.equal(stripForSpeech('# عنوان\n* [لینک](http://x) 🚀'), 'عنوان\n لینک');
});

test('converse schema is Gemini-clean and prompt addresses the user by name', () => {
  const s = JSON.stringify(toGeminiSchema(converseSchema()));
  assert.ok(!s.includes('additionalProperties'));
  assert.match(conversePrompt({ userName: 'عرفان' }), /عرفان/);
  assert.match(conversePrompt(), /"task"/);
});

test('pcmToWav writes a valid RIFF header', () => {
  const wav = pcmToWav(Buffer.alloc(480), 24000);
  assert.equal(wav.toString('ascii', 0, 4), 'RIFF');
  assert.equal(wav.toString('ascii', 8, 12), 'WAVE');
  assert.equal(wav.readUInt32LE(24), 24000);
  assert.equal(wav.readUInt32LE(40), 480);
  assert.equal(wav.length, 524);
  assert.equal(rateFromMime('audio/L16;codec=pcm;rate=16000'), 16000);
  assert.equal(pickVoice('kore'), 'Kore');
});

// ------------------------------------------------------------- /api/converse
test('converse requires the device token', async () => {
  const res = makeRes();
  await handleConverse(req({ utterance: 'سلام' }, {}), res);
  assert.equal(res.statusCode, 401);
});

test('converse rejects an empty utterance', async () => {
  const res = makeRes();
  await handleConverse(req({ utterance: '  ' }), res);
  assert.equal(res.statusCode, 400);
});

test('converse chat turn sends history and returns reply_text', async () => {
  reply = () => gem({ reply_text: 'سلام عرفان! خوبم، تو چطوری؟', intent: 'chat', task_goal: '', end_conversation: false });
  const res = makeRes();
  await handleConverse(req({ utterance: 'سلام خوبی؟', history: [{ role: 'user', content: 'اسمم عرفانه' }, { role: 'assistant', content: 'خوشبختم' }, { role: 'bogus', content: 'x' }] }), res);
  assert.equal(res.statusCode, 200);
  const b = res.json();
  assert.equal(b.intent, 'chat');
  assert.equal(b.end_conversation, false);
  assert.match(b.reply_text, /عرفان/);
  const sent = received[0].body;
  const userText = sent.contents[0].parts[0].text;
  assert.match(userText, /اسمم عرفانه/);
  assert.ok(!userText.includes('bogus'));
  assert.match(sent.systemInstruction.parts[0].text, /جارویس/);
  assert.equal(sent.generationConfig.temperature, 0.4);
  assert.ok(!res.raw.toString().includes('test-key-123456'));
});

test('converse task turn returns task_goal', async () => {
  reply = () => gem({ reply_text: 'باشه، الان.', intent: 'task', task_goal: 'یک آلارم برای ساعت ۷ صبح فردا تنظیم کن', end_conversation: false });
  const res = makeRes();
  await handleConverse(req({ utterance: 'فردا ساعت هفت بیدارم کن' }), res);
  const b = res.json();
  assert.equal(b.intent, 'task');
  assert.match(b.task_goal, /آلارم/);
});

test('converse goodbye fast path does not call the model', async () => {
  const res = makeRes();
  await handleConverse(req({ utterance: 'خدافظ' }), res);
  const b = res.json();
  assert.equal(b.end_conversation, true);
  assert.equal(b.model, 'goodbye-rule');
  assert.equal(received.length, 0);
});

test('converse maps a model 401 to a Persian bad_key error', async () => {
  reply = () => ({ status: 403, data: { error: { message: 'API key not valid' } } });
  const res = makeRes();
  await handleConverse(req({ utterance: 'سلام' }), res);
  assert.equal(res.statusCode, 502);
  assert.equal(res.json().error, 'bad_key');
});

// ------------------------------------------------------------------ /api/tts
test('tts returns a WAV built from Gemini PCM', async () => {
  const pcm = Buffer.alloc(4800, 1);
  reply = () => ({ data: { candidates: [{ content: { parts: [{ inlineData: { mimeType: 'audio/L16;codec=pcm;rate=24000', data: pcm.toString('base64') } }] } }] } });
  const res = makeRes();
  await handleTts(req({ text: 'سلام عرفان', voice: 'Kore' }), res);
  assert.equal(res.statusCode, 200);
  assert.equal(res.headers['content-type'], 'audio/wav');
  assert.equal(res.raw.toString('ascii', 0, 4), 'RIFF');
  assert.equal(res.raw.length, 44 + 4800);
  const sent = received[0].body;
  assert.deepEqual(sent.generationConfig.responseModalities, ['AUDIO']);
  assert.equal(sent.generationConfig.speechConfig.voiceConfig.prebuiltVoiceConfig.voiceName, 'Kore');
  assert.match(received[0].url, /tts:generateContent/);
});

test('tts falls through to the next model when the first is unavailable', async () => {
  process.env.GEMINI_TTS_MODELS = 'missing-tts,good-tts';
  reply = (url) => (url.includes('missing-tts')
    ? { status: 404, data: { error: { message: 'not found' } } }
    : { data: { candidates: [{ content: { parts: [{ inlineData: { mimeType: 'audio/L16;rate=24000', data: Buffer.alloc(10).toString('base64') } }] } }] } });
  const res = makeRes();
  await handleTts(req({ text: 'سلام' }), res);
  assert.equal(res.statusCode, 200);
  assert.equal(res.headers['x-tts-model'], 'good-tts');
});

test('tts rejects empty and over-long text, and needs the token', async () => {
  let res = makeRes(); await handleTts(req({ text: '' }), res); assert.equal(res.statusCode, 400);
  res = makeRes(); await handleTts(req({ text: 'ا'.repeat(900) }), res); assert.equal(res.statusCode, 413);
  res = makeRes(); await handleTts(req({ text: 'سلام' }, {}), res); assert.equal(res.statusCode, 401);
});

test('health reports v3 and lists models by name when asked', async () => {
  reply = () => ({ data: { models: [{ name: 'models/gemini-x' }, { name: 'models/gemini-x-tts' }] } });
  const res = makeRes();
  await handleHealth(req(null, auth, 'GET', '/api/health?models=1'), res);
  const b = res.json();
  assert.equal(b.version, '4.0.0');
  assert.deepEqual(b.models, ['gemini-x', 'gemini-x-tts']);
  assert.ok(!res.raw.toString().includes('test-key-123456'));
});

test('converse retries once on malformed model JSON', async () => {
  let n = 0;
  reply = () => (++n === 1
    ? { data: { candidates: [{ content: { parts: [{ text: 'not json at all' }] } }] } }
    : gem({ reply_text: 'باشه.', intent: 'task', task_goal: 'آلارم ساعت ۷ صبح', end_conversation: false }));
  const res = makeRes();
  await handleConverse(req({ utterance: 'ساعت هفت بیدارم کن' }), res);
  assert.equal(res.statusCode, 200);
  assert.equal(res.json().intent, 'task');
  assert.equal(n, 2);
});

test('a goodbye reply ends the conversation even without the flag', () => {
  assert.equal(validateConverse({ reply_text: 'نوش جان، فعلاً خدانگهدار.', intent: 'chat' }).end_conversation, true);
});

test('converse retries once when the model stalls', async () => {
  process.env.CONVERSE_TIMEOUT_MS = '150';
  let n = 0;
  await new Promise((r) => fake.close(r));
  fake = http.createServer((rq, rs) => {
    rq.on('data', () => {});
    rq.on('end', () => {
      n++;
      const send = () => { rs.setHeader('Content-Type', 'application/json'); rs.end(JSON.stringify(gem({ reply_text: 'کانبرا', intent: 'chat' }).data)); };
      if (n === 1) setTimeout(send, 600); else send();
    });
  });
  await new Promise((r) => fake.listen(0, '127.0.0.1', r));
  process.env.GEMINI_ENDPOINT_OVERRIDE = `http://127.0.0.1:${fake.address().port}/models`;
  const res = makeRes();
  await handleConverse(req({ utterance: 'پایتخت استرالیا؟' }), res);
  delete process.env.CONVERSE_TIMEOUT_MS;
  assert.equal(res.statusCode, 200);
  assert.equal(res.json().reply_text, 'کانبرا');
  assert.ok(n >= 2);
});

test('a truncated (MAX_TOKENS) task answer is salvaged without a second call', async () => {
  let n = 0;
  const truncated = '{"reply_text": "باشه عرفان.", "intent": "task", "task_goal": "یک آلارم برای ساعت هفت صبح فردا تنظیم کن. و اگر بیدار نشد دوباره و دوباره و';
  reply = () => { n++; return { data: { candidates: [{ content: { parts: [{ text: truncated }] }, finishReason: 'MAX_TOKENS' }] } }; };
  const res = makeRes();
  await handleConverse(req({ utterance: 'ساعت هفت بیدارم کن' }), res);
  const b = res.json();
  assert.equal(res.statusCode, 200);
  assert.equal(b.intent, 'task');
  assert.equal(b.task_goal, 'یک آلارم برای ساعت هفت صبح فردا تنظیم کن.');
  assert.equal(n, 1);
});

test('tidyGoal drops a trailing ramble but keeps chains (v3.3)', async () => {
  const { tidyGoal } = await import('../lib/converse.js');
  assert.equal(tidyGoal('آلارم ساعت ۷ را تنظیم کن. و بعد هم...'), 'آلارم ساعت ۷ را تنظیم کن.');
  assert.equal(tidyGoal('زنگ ۷ صبح Note: 2026-11-29 alarm'), 'زنگ ۷ صبح');
  // v3.3: the cap is wide enough for a chained request (was 30 words, which cut chains).
  assert.equal(tidyGoal(Array(300).fill('کلمه').join(' ')).split(' ').length, 160);
  assert.equal(tidyGoal('اینستاگرام رو باز کن. عرفان رو جستجو کن. بهش پیام بده سلام.'), 'اینستاگرام رو باز کن. عرفان رو جستجو کن. بهش پیام بده سلام.');
});
