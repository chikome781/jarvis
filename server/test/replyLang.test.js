import test from 'node:test';
import assert from 'node:assert/strict';
import { enforceReplyLang, validateConverse, buildConverseUser, isWakeName } from '../lib/converse.js';

test('#5 enforceReplyLang drops >60% Latin sentences for fa', () => {
  const mixed = 'Get dressed with me. Welcome to my closet. می‌تونیم با هم لباس بزنیم، خوش آمدی.';
  assert.equal(enforceReplyLang(mixed, 'fa'), 'می‌تونیم با هم لباس بزنیم، خوش آمدی.');
  const v = validateConverse({ reply_text: mixed, intent: 'chat' }, 'این چیه؟', { replyLang: 'fa' });
  assert.equal(v.reply_text, 'می‌تونیم با هم لباس بزنیم، خوش آمدی.');
});

test('#7 buildConverseUser payload always contains current_task even when null', () => {
  const payload = buildConverseUser({ utterance: 'سلام', history: [] });
  assert.match(payload, /"current_task":null/);
});

test('#8 [ABANDONED] prevents auto-resuming abandoned task on vague reply', () => {
  const history = [
    { role: 'user', content: 'اینستاگرام رو باز کن' },
    { role: 'assistant', content: '[task: اینستاگرام] steps: open_app(Instagram) ok; [ABANDONED] stopped by user' },
  ];
  const v = validateConverse(
    { reply_text: 'باشه ادامه می‌دم', intent: 'task', task_goal: 'اینستاگرام رو باز کن' },
    'خب',
    { replyLang: 'fa', history },
  );
  assert.equal(v.intent, 'chat');
  assert.equal(v.task_goal, '');
});

test('#2 bare wake name is never a task', () => {
  assert.equal(isWakeName('جارویس'), true);
  const v = validateConverse({ intent: 'task', task_goal: 'جارویس', reply_text: 'باشه' }, 'جارویس');
  assert.equal(v.intent, 'chat');
  assert.equal(v.task_goal, '');
});
