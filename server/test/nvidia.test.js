import { test, beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { nvidiaProvider } from '../lib/providers/nvidia.js';

let fake; let received = []; let reply = () => ({ status: 200, data: {} });
beforeEach(async () => {
  received = [];
  if (fake) await new Promise((r) => fake.close(r));
  fake = http.createServer((rq, rs) => {
    let b = ''; rq.on('data', (c) => { b += c; });
    rq.on('end', () => {
      const parsed = b ? JSON.parse(b) : {};
      received.push({ url: rq.url, headers: rq.headers, body: parsed });
      const { status = 200, data } = reply(rq.url, parsed);
      rs.statusCode = status; rs.setHeader('Content-Type', 'application/json'); rs.end(JSON.stringify(data));
    });
  });
  await new Promise((r) => fake.listen(0, '127.0.0.1', r));
  process.env.NVIDIA_BASE_URL = `http://127.0.0.1:${fake.address().port}/v1`;
  process.env.NVIDIA_API_KEY = 'test-nvidia-key';
  delete process.env.NVIDIA_THINKING;
});
after(async () => { if (fake) await new Promise((r) => fake.close(r)); });

const completion = (obj) => ({
  choices: [{ message: { content: JSON.stringify(obj) }, finish_reason: 'stop' }],
  usage: { total_tokens: 42 },
});

test('generatePlan throws without an API key', async () => {
  delete process.env.NVIDIA_API_KEY;
  await assert.rejects(
    () => nvidiaProvider.generatePlan({ system: 's', user: 'u' }),
    /No NVIDIA key/,
  );
});

test('generatePlan sends the chat-completions request and parses JSON out of the reply', async () => {
  reply = () => ({ status: 200, data: completion({ steps: [] }) });
  const result = await nvidiaProvider.generatePlan({ system: 'sys', user: 'hello', schema: { type: 'object' } });
  assert.deepEqual(result.json, { steps: [] });
  assert.equal(result.finishReason, 'stop');
  assert.equal(received.length, 1);
  assert.equal(received[0].headers.authorization, 'Bearer test-nvidia-key');
  assert.equal(received[0].body.messages[0].role, 'system');
  assert.match(received[0].body.messages[0].content, /JSON schema/);
});

test('generatePlan embeds an image as an image_url content part when provided', async () => {
  reply = () => ({ status: 200, data: completion({ ok: true }) });
  await nvidiaProvider.generatePlan({
    system: 'sys', user: 'describe', image: { data: 'ZmFrZQ==', mime: 'image/png' },
  });
  const userMsg = received[0].body.messages[1];
  assert.ok(Array.isArray(userMsg.content));
  assert.equal(userMsg.content[1].image_url.url, 'data:image/png;base64,ZmFrZQ==');
});

test('generatePlan throws providerError on a non-OK response', async () => {
  reply = () => ({ status: 500, data: { error: 'boom' } });
  await assert.rejects(() => nvidiaProvider.generatePlan({ system: 's', user: 'u' }));
});

test('generatePlan throws on an empty completion', async () => {
  reply = () => ({ status: 200, data: { choices: [{ message: { content: '' }, finish_reason: 'length' }] } });
  await assert.rejects(
    () => nvidiaProvider.generatePlan({ system: 's', user: 'u' }),
    (err) => err.code === 'empty_response' && err.finishReason === 'length',
  );
});

test('generatePlan sets enable_thinking and reasoning_budget only when NVIDIA_THINKING=1', async () => {
  reply = () => ({ status: 200, data: completion({ ok: true }) });
  await nvidiaProvider.generatePlan({ system: 's', user: 'u' });
  assert.equal(received[0].body.chat_template_kwargs.enable_thinking, false);
  assert.equal('reasoning_budget' in received[0].body, false);

  process.env.NVIDIA_THINKING = '1';
  await nvidiaProvider.generatePlan({ system: 's', user: 'u' });
  assert.equal(received[1].body.chat_template_kwargs.enable_thinking, true);
  assert.ok(received[1].body.reasoning_budget > 0);
});
