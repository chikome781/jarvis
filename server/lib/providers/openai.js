/**
 * OpenAI provider — structured output via response_format.json_schema.
 */

import { fetchWithTimeout, parseJson, providerError } from './gemini.js';
import { kaggleEnabled, kaggleProxy, resetKaggleCache } from '../kaggle.js';

/** Claude (via the Kaggle proxy) rejects numeric/length limits in JSON schemas. */
function looseSchema(node) {
  if (Array.isArray(node)) return node.map(looseSchema);
  if (!node || typeof node !== 'object') return node;
  const out = {};
  for (const [k, v] of Object.entries(node)) {
    if (['maxItems', 'minItems', 'maxLength', 'minLength', 'maximum', 'minimum', 'pattern', 'format'].includes(k)) continue;
    out[k] = looseSchema(v);
  }
  return out;
}

export const openaiProvider = {
  name: 'openai',

  async generatePlan({ system, user, schema, image, apiKey, model: modelOverride, timeoutMs = 45000, signal, temperature = 0.2, maxOutputTokens = 2048 }) {
    let key = apiKey || process.env.OPENAI_API_KEY;
    let kaggleBase = null;
    if (!key && kaggleEnabled()) {
      const kp = await kaggleProxy();
      key = kp.key; kaggleBase = kp.openaiBase;
    }
    if (!key) throw Object.assign(new Error('No Openai key: set it in the app settings or OPENAI_API_KEY'), { code: 'no_key' });

    const model = modelOverride || process.env.OPENAI_MODEL || 'gpt-4o-mini';
    const userContent = image && image.data
      ? [{ type: 'text', text: user }, { type: 'image_url', image_url: { url: `data:${image.mime || 'image/jpeg'};base64,${image.data}` } }]
      : user;
    const base = kaggleBase || (process.env.OPENAI_BASE_URL || 'https://api.openai.com/v1').replace(/\/$/, '');

    const body = {
      model,
      // The Kaggle proxy rejects temperature for some models; leave it at the default there.
      ...(kaggleBase ? {} : { temperature }),
      max_tokens: maxOutputTokens,
      messages: [
        { role: 'system', content: system },
        { role: 'user', content: userContent },
      ],
      response_format: {
        type: 'json_schema',
        json_schema: { name: 'jarvis_plan', strict: false, schema: kaggleBase ? looseSchema(schema) : schema },
      },
    };
    // Claude's structured output caps optional fields (24); our plan schema has more,
    // so for Claude the schema rides in the system prompt instead.
    if (/claude/i.test(model)) {
      delete body.response_format;
      body.messages[0].content = `${system}\n\nReply with ONE JSON object only (no markdown, no prose) that matches this JSON schema:\n${JSON.stringify(looseSchema(schema))}`;
      const u = body.messages[1];
      const tail = '\n\n(Output: the JSON object only, starting with {.)';
      if (typeof u.content === 'string') u.content += tail; else u.content[0].text += tail;
    }

    const post = (k) => fetchWithTimeout(`${base}/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${k}` },
      body: JSON.stringify(body),
    }, timeoutMs, signal);
    let res = await post(key);
    if (kaggleBase && (res.status === 401 || res.status === 403)) {
      resetKaggleCache();
      res = await post((await kaggleProxy({ fresh: true })).key);
    }

    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw providerError('openai', res.status, data);

    const choice = data?.choices?.[0];
    const text = choice?.message?.content || '';
    if (!text) {
      throw Object.assign(new Error('OpenAI returned an empty response'), {
        code: 'empty_response',
        finishReason: choice?.finish_reason,
      });
    }

    return {
      json: parseJson(text),
      usage: data?.usage || {},
      finishReason: choice?.finish_reason || 'stop',
      model,
    };
  },
};
