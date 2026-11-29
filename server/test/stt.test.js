import { test, beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { handleConverse, handleStt } from '../lib/handler.js';
import { _resetMemoryLimiter } from '../lib/ratelimit.js';
import { readAudio, isSilent, speechActivity, cleanTranscript, normLang, converseAudioPrompt, sttPrompt } from '../lib/stt.js';
import { conversePrompt } from '../lib/converse.js';
import { pcmToWav } from '../lib/tts.js';

const TOKEN = 'stt-token';
const auth = { authorization: `Bearer ${TOKEN}` };
function synth(loud) {
  const pcm = Buffer.alloc(16000 * 2);
  for (let i = 0; i < 16000; i++) {
    const amp = loud && i > 6000 && i < 14000 ? 5000 : 40;
    pcm.writeInt16LE(Math.round(amp * Math.sin(i / 5) + (i % 7) - 3), i * 2);
  }
  return pcmToWav(pcm, 16000).toString('base64');
}
const WAV = synth(true);
const QUIET = synth(false);

function makeRes() {
  return {
    statusCode: 0, headers: {}, chunks: [],
    setHeader(k, v) { this.headers[k.toLowerCase()] = v; },
    end(c) { if (c) this.chunks.push(Buffer.isBuffer(c) ? c : Buffer.from(c)); },
    json() { return JSON.parse(Buffer.concat(this.chunks).toString('utf8') || '{}'); },
  };
}
const req = (body, headers = auth) => ({ method: 'POST', headers, body, url: '/' });

let fake; let received = []; let reply = () => ({});
beforeEach(async () => {
  process.env.JARVIS_DEVICE_TOKEN = TOKEN;
  process.env.AI_PROVIDER = 'gemini';
  process.env.GEMINI_API_KEY = 'test-key-123456';
  process.env.RATE_LIMIT_PER_MIN = '100';
  _resetMemoryLimiter();
  received = [];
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
});
after(async () => { if (fake) await new Promise((r) => fake.close(r)); delete process.env.GEMINI_ENDPOINT_OVERRIDE; });
const gem = (obj) => ({ data: { candidates: [{ content: { parts: [{ text: JSON.stringify(obj) }] }, finishReason: 'STOP' }] } });

test('readAudio validates base64 and mime', () => {
  assert.equal(readAudio({}).audio, null);
  assert.equal(readAudio({ audio: 'abc' }).error, 'bad_audio');
  assert.equal(readAudio({ audio: 'A'.repeat(3_000_001) }).error, 'audio_too_long');
  const ok = readAudio({ audio: `data:audio/wav;base64,${WAV}`, audioMime: 'audio/x-wav' });
  assert.equal(ok.mime, 'audio/wav');
  assert.ok(ok.audio.startsWith('UklGR'));
  assert.equal(readAudio({ audio: WAV, audioMime: 'text/html' }).mime, 'audio/wav');
});

test('cleanTranscript drops non-speech markers; normLang guesses script', () => {
  assert.equal(cleanTranscript('[silence]'), '');
  assert.equal(cleanTranscript(' … '), '');
  assert.equal(cleanTranscript('«سلام جارویس»'), 'سلام جارویس');
  assert.equal(normLang('', 'سلام'), 'fa');
  assert.equal(normLang('', 'hello'), 'en');
  assert.equal(normLang('mixed', 'x'), 'mixed');
});

test('prompts: Persian-first hearing, reply follows the spoken language', () => {
  assert.match(sttPrompt(), /Persian script/);
  assert.match(sttPrompt(), /Do NOT translate/);
  const p = converseAudioPrompt({ userName: 'عرفان' });
  assert.match(p, /"transcript"/);
  assert.match(p, /عرفان/);
  assert.match(conversePrompt(), /Never answer a Persian sentence in English/);
});

test('stt sends the audio inline and returns the transcript', async () => {
  reply = () => gem({ transcript: 'فارسی صحبت کن', lang: 'fa' });
  const res = makeRes();
  await handleStt(req({ audio: WAV, audioMime: 'audio/wav' }), res);
  assert.equal(res.statusCode, 200);
  const b = res.json();
  assert.equal(b.transcript, 'فارسی صحبت کن');
  assert.equal(b.lang, 'fa');
  assert.equal(b.empty, false);
  const part = received[0].body.contents[0].parts[1];
  assert.equal(part.inline_data.mime_type, 'audio/wav');
  assert.equal(part.inline_data.data, WAV);
  assert.equal(received[0].body.generationConfig.temperature, 0);
});

test('stt needs token and audio', async () => {
  let res = makeRes(); await handleStt(req({ audio: WAV }, {}), res); assert.equal(res.statusCode, 401);
  res = makeRes(); await handleStt(req({}), res); assert.equal(res.statusCode, 400);
});

test('converse with audio: transcript + Persian reply in ONE model call', async () => {
  reply = () => gem({ transcript: 'سلام جارویس خوبی', lang: 'fa', reply_text: 'سلام عرفان! خوبم.', intent: 'chat', task_goal: '', end_conversation: false });
  const res = makeRes();
  await handleConverse(req({ audio: WAV, audioMime: 'audio/wav', history: [{ role: 'user', content: 'قبلی' }] }), res);
  assert.equal(res.statusCode, 200);
  const b = res.json();
  assert.equal(b.transcript, 'سلام جارویس خوبی');
  assert.equal(b.reply_text, 'سلام عرفان! خوبم.');
  assert.equal(b.intent, 'chat');
  assert.equal(received.length, 1);
  assert.match(received[0].body.systemInstruction.parts[0].text, /Transcribe EXACTLY/);
  assert.match(received[0].body.contents[0].parts[0].text, /قبلی/);
});

test('converse with audio: silence gives empty=true and no reply', async () => {
  reply = () => gem({ transcript: '', lang: '', reply_text: 'ببخشید؟', intent: 'chat' });
  const res = makeRes();
  await handleConverse(req({ audio: WAV }), res);
  const b = res.json();
  assert.equal(b.empty, true);
  assert.equal(b.reply_text, '');
});

test('converse with audio: spoken goodbye ends the session', async () => {
  reply = () => gem({ transcript: 'خدافظ', lang: 'fa', reply_text: 'باشه', intent: 'chat' });
  const res = makeRes();
  await handleConverse(req({ audio: WAV }), res);
  const b = res.json();
  assert.equal(b.end_conversation, true);
  assert.match(b.reply_text, /خدانگهدار/);
});

test('converse with audio: a task is returned with its goal', async () => {
  reply = () => gem({ transcript: 'تلگرام رو باز کن', lang: 'mixed', reply_text: 'باشه.', intent: 'task', task_goal: 'برنامه تلگرام را باز کن' });
  const res = makeRes();
  await handleConverse(req({ audio: WAV }), res);
  const b = res.json();
  assert.equal(b.intent, 'task');
  assert.match(b.task_goal, /تلگرام/);
});

test('server VAD: noise-only WAV never reaches the model', async () => {
  assert.equal(isSilent(QUIET), true);
  assert.equal(isSilent(WAV), false);
  assert.ok(speechActivity(WAV).speechMs >= 400);
  assert.equal(speechActivity('bm90IGEgd2F2').checked, false);
  reply = () => gem({ transcript: 'جمله‌ی ساختگی', reply_text: 'x', intent: 'task', task_goal: 'y' });
  let res = makeRes();
  await handleConverse(req({ audio: QUIET }), res);
  assert.equal(res.json().empty, true);
  res = makeRes();
  await handleStt(req({ audio: QUIET }), res);
  assert.equal(res.json().empty, true);
  assert.equal(received.length, 0);
});
