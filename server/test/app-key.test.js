import { test } from 'node:test';
import assert from 'node:assert/strict';
import { selectProvider } from '../lib/handler.js';

test('app headers choose provider, key and model', () => {
  const sel = selectProvider({ headers: { 'x-ai-provider': 'OpenRouter', 'x-ai-key': 'sk-or-abcdefghijklmnop', 'x-ai-model': 'openai/gpt-4o' } });
  assert.equal(sel.providerName, 'openrouter');
  assert.equal(sel.apiKey, 'sk-or-abcdefghijklmnop');
  assert.equal(sel.model, 'openai/gpt-4o');
});

test('no headers falls back to env provider and no app key', () => {
  process.env.AI_PROVIDER = 'gemini';
  const sel = selectProvider({ headers: {} });
  assert.equal(sel.providerName, 'gemini');
  assert.equal(sel.apiKey, null);
});

test('unknown provider from the app is a 400', () => {
  const sel = selectProvider({ headers: { 'x-ai-provider': 'nope' } });
  assert.equal(sel.status, 400);
});

test('malformed key is rejected', () => {
  const sel = selectProvider({ headers: { 'x-ai-key': 'has space in it' } });
  assert.equal(sel.status, 400);
});
