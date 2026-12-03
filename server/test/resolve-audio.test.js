import { test, beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import handler from '../api/resolve-audio.js';
import { _resetMemoryLimiter } from '../lib/ratelimit.js';

const TOKEN = 'audio-token';
const auth = { authorization: `Bearer ${TOKEN}` };

function makeRes() {
  return {
    statusCode: 0, headers: {}, chunks: [],
    setHeader(k, v) { this.headers[k.toLowerCase()] = v; },
    end(c) { if (c) this.chunks.push(Buffer.isBuffer(c) ? c : Buffer.from(c)); },
    json() { return JSON.parse(Buffer.concat(this.chunks).toString('utf8') || '{}'); },
  };
}
const req = (body, { method = 'POST', headers = auth } = {}) => ({ method, headers, body, url: '/', [Symbol.asyncIterator]: async function* () {} });

let fake; let received = []; let reply = () => ({ status: 200, data: { audio_url: 'https://cdn.example.com/a.m4a' } });
beforeEach(async () => {
  process.env.JARVIS_DEVICE_TOKEN = TOKEN;
  process.env.RATE_LIMIT_PER_MIN = '100';
  _resetMemoryLimiter();
  received = [];
  if (fake) await new Promise((r) => fake.close(r));
  fake = http.createServer((rq, rs) => {
    let b = ''; rq.on('data', (c) => { b += c; });
    rq.on('end', () => {
      const parsed = b ? JSON.parse(b) : {};
      received.push({ headers: rq.headers, body: parsed });
      const { status = 200, data } = reply();
      rs.statusCode = status; rs.setHeader('Content-Type', 'application/json'); rs.end(JSON.stringify(data));
    });
  });
  await new Promise((r) => fake.listen(0, '127.0.0.1', r));
  process.env.AUDIO_RESOLVER_URL = `http://127.0.0.1:${fake.address().port}/resolve`;
  delete process.env.AUDIO_RESOLVER_TOKEN;
});
after(async () => { if (fake) await new Promise((r) => fake.close(r)); delete process.env.AUDIO_RESOLVER_URL; });

test('rejects non-POST methods', async () => {
  const res = makeRes();
  await handler(req({}, { method: 'GET' }), res);
  assert.equal(res.statusCode, 405);
});

test('requires auth', async () => {
  const res = makeRes();
  await handler(req({ query: 'x' }, { headers: {} }), res);
  assert.equal(res.statusCode, 401);
});

test('501s with a clear message when no resolver is configured', async () => {
  delete process.env.AUDIO_RESOLVER_URL;
  const res = makeRes();
  await handler(req({ query: 'some song' }), res);
  assert.equal(res.statusCode, 501);
  assert.equal(res.json().error, 'audio_resolver_not_configured');
});

test('400s on a missing query', async () => {
  const res = makeRes();
  await handler(req({}), res);
  assert.equal(res.statusCode, 400);
  assert.equal(res.json().error, 'missing_query');
});

test('forwards the query to the resolver and returns a direct audio URL', async () => {
  reply = () => ({ status: 200, data: { audio_url: 'https://cdn.example.com/song.m4a', title: 'Song', ext: 'm4a', bitrate: '256' } });
  const res = makeRes();
  await handler(req({ query: 'some song', bitrate: '256' }), res);
  assert.equal(res.statusCode, 200);
  const b = res.json();
  assert.equal(b.audio_url, 'https://cdn.example.com/song.m4a');
  assert.equal(b.title, 'Song');
  assert.equal(b.bitrate, '256');
  assert.equal(received[0].body.query, 'some song');
});

test('sends the resolver token as a bearer header when configured', async () => {
  process.env.AUDIO_RESOLVER_TOKEN = 'resolver-secret';
  const res = makeRes();
  await handler(req({ query: 'x' }), res);
  assert.equal(received[0].headers.authorization, 'Bearer resolver-secret');
});

test('502s when the resolver responds without an audio_url', async () => {
  reply = () => ({ status: 200, data: {} });
  const res = makeRes();
  await handler(req({ query: 'x' }), res);
  assert.equal(res.statusCode, 502);
  assert.equal(res.json().error, 'resolve_failed');
});

test('502s when the resolver errors out', async () => {
  reply = () => ({ status: 500, data: { error: 'boom' } });
  const res = makeRes();
  await handler(req({ query: 'x' }), res);
  assert.equal(res.statusCode, 502);
});

test('400s on an unparsable body', async () => {
  const res = makeRes();
  const badReq = { method: 'POST', headers: auth, url: '/', body: '{not json' };
  await handler(badReq, res);
  assert.equal(res.statusCode, 400);
});
