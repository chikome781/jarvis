import { test } from 'node:test';
import assert from 'node:assert/strict';
import { validatePlan, validateStepResponse } from '../lib/validate.js';
import { buildUserMessage } from '../lib/handler.js';
import { isSilent } from '../lib/stt.js';
import { tidyGoal, validateConverse } from '../lib/converse.js';
import { ACTIONS } from '../lib/actions.js';
import { systemPrompt, stepPrompt } from '../lib/prompt.js';

// v3.3 bug A/F: Galaxy A15, Samsung Messages. The model sent clear + type + send
// + finish("ارسال شد") in ONE batch; the phone ran them blind and said "sent".
const falseClaim = 'انجام شد، پیام با شماره جدید ارسال شد';

test('finish batched with state-changing steps becomes: run steps, then a fresh read_screen', () => {
  const { plan, dropped } = validatePlan({
    speech: falseClaim,
    done: true,
    steps: [
      { action: 'tap_text', params: { text: 'علی احمدی' } },
      { action: 'type_text', params: { text: '۰۹۳۷۳۱۱۷۸۸۸' } },
      { action: 'tap_text', params: { text: 'Send' } },
      { action: 'finish', params: { summary: falseClaim } },
    ],
  });
  assert.deepEqual(plan.steps.map((s) => s.action), ['tap_text', 'type_text', 'tap_text', 'read_screen']);
  assert.equal(plan.done, false);
  assert.equal(plan.verify_pending, true);
  assert.ok(!plan.speech.includes('ارسال شد'), 'the unverified claim must not be spoken');
  assert.ok(dropped.some((d) => d.includes('finish')));
});

test('a finish after only looking steps is kept', () => {
  const { plan } = validatePlan({ speech: 'باتری ۸۰ درصد است', done: true, steps: [{ action: 'get_battery', params: {} }, { action: 'finish', params: { summary: 'باتری ۸۰ درصد است' } }] });
  assert.equal(plan.steps.at(-1).action, 'finish');
  assert.equal(plan.done, true);
});

test('step mode: an action with done=true is followed by a read_screen, not believed', () => {
  const { plan } = validateStepResponse({ speech: falseClaim, done: true, step: { action: 'tap_text', params: { text: 'Send' } } });
  assert.equal(plan.done, false);
  assert.deepEqual(plan.steps.map((s) => s.action), ['tap_text', 'read_screen']);
  assert.equal(plan.speech, '');
});

test('the alert and the fresh screen reach the model in step mode', () => {
  const user = buildUserMessage({
    mode: 'step', history: [], utterance: '',
    observation: { action: 'type_text', ok: true, fresh: true, alert: "Can't add recipient / Their phone number isn't valid.", data: 'SCREEN NOW ...\n[0] button "OK" id=button1 bounds=[800,2120][1000,2220] C' },
  });
  assert.match(user, /ALERT ON SCREEN: Can't add recipient/);
  assert.match(user, /button "OK"/);
  assert.match(user, /fresh/i);
});

test('prompts tell the model to verify before claiming success', () => {
  for (const p of [systemPrompt({}), stepPrompt({})]) {
    assert.match(p, /only claim success if the screen proves it/i);
    assert.match(p, /ALERT/);
  }
});

test('submit and clear_text exist', () => {
  assert.ok(ACTIONS.submit);
  assert.ok(ACTIONS.clear_text);
});

// bug E: quiet speech accepted by the phone's VAD was thrown away by the server as "silent".
function wav(pcm) {
  const b = Buffer.alloc(44 + pcm.length * 2);
  b.write('RIFF', 0); b.writeUInt32LE(36 + pcm.length * 2, 4); b.write('WAVE', 8);
  b.write('fmt ', 12); b.writeUInt32LE(16, 16); b.writeUInt16LE(1, 20); b.writeUInt16LE(1, 22);
  b.writeUInt32LE(16000, 24); b.writeUInt32LE(32000, 28); b.writeUInt16LE(2, 32); b.writeUInt16LE(16, 34);
  b.write('data', 36); b.writeUInt32LE(pcm.length * 2, 40);
  pcm.forEach((v, i) => b.writeInt16LE(Math.max(-32768, Math.min(32767, Math.round(v))), 44 + i * 2));
  return b.toString('base64');
}
test('quiet speech (A15 mic, ~280 RMS) that the phone recorded is not called silence', () => {
  const pcm = [];
  let seed = 3; const rnd = () => ((seed = (seed * 1103515245 + 12345) % 2147483648) / 2147483648) * 80 - 40;
  for (let i = 0; i < 16 * 500; i++) pcm.push(rnd());
  for (let i = 0; i < 16 * 1000; i++) pcm.push(400 * Math.sin(2 * Math.PI * 200 * i / 16000));
  for (let i = 0; i < 16 * 250; i++) pcm.push(rnd());
  assert.equal(isSilent(wav(pcm)), false);
  // pure room noise is still silence
  const noise = []; for (let i = 0; i < 16 * 1500; i++) noise.push(rnd());
  assert.equal(isSilent(wav(noise)), true);
});

// chains: the goal must carry every part, in order
test('a 4-step chain survives tidyGoal and converse validation in order', () => {
  const goal = 'اینستاگرام رو باز کن. عرفان رو جستجو کن. پروفایلش رو باز کن. بعد بهش پیام بده «سلام، فردا ساعت ۵ میام» و بفرست.';
  const t = tidyGoal(goal);
  const parts = ['اینستاگرام', 'جستجو', 'پروفایلش', 'پیام بده'];
  let last = -1;
  for (const p of parts) { const i = t.indexOf(p); assert.ok(i > last, `"${p}" missing or out of order in: ${t}`); last = i; }
  const out = validateConverse({ reply_text: 'باشه', intent: 'task', task_goal: goal }, goal);
  assert.ok(out.task_goal.includes('پیام بده'));
});

test('tidyGoal still cuts a rambling note', () => {
  assert.equal(tidyGoal('زنگ ساعت ۷ را تنظیم کن (Note: the user may want more)'), 'زنگ ساعت ۷ را تنظیم کن');
});
