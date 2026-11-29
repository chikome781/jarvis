/**
 * OpenAI provider — structured output via response_format.json_schema.
 */

import { fetchWithTimeout, parseJson, providerError } from './gemini.js';

export const openaiProvider = {
  name: 'openai',

  async generatePlan({ system, user, schema, image, apiKey, model: modelOverride, timeoutMs = 45000, signal, temperature = 0.2, maxOutputTokens = 2048 }) {
    const key = apiKey || process.env.OPENAI_API_KEY;
    if (!key) throw Object.assign(new Error('No Openai key: set it in the app settings or OPENAI_API_KEY'), { code: 'no_key' });

    const model = modelOverride || process.env.OPENAI_MODEL || 'gpt-4o-mini';
    const userContent = image && image.data
      ? [{ type: 'text', text: user }, { type: 'image_url', image_url: { url: `data:${image.mime || 'image/jpeg'};base64,${image.data}` } }]
      : user;
    const base = (process.env.OPENAI_BASE_URL || 'https://api.openai.com/v1').replace(/\/$/, '');

    const body = {
      model,
      temperature,
      max_tokens: maxOutputTokens,
      messages: [
        { role: 'system', content: system },
        { role: 'user', content: userContent },
      ],
      response_format: {
        type: 'json_schema',
        json_schema: { name: 'jarvis_plan', strict: false, schema },
      },
    };

    const res = await fetchWithTimeout(`${base}/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${key}` },
      body: JSON.stringify(body),
    }, timeoutMs, signal);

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
