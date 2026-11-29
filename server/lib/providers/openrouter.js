/**
 * OpenRouter provider — OpenAI-compatible, but only json_object is guaranteed,
 * so the schema is embedded in the prompt and validate.js does the enforcing.
 */

import { fetchWithTimeout, parseJson, providerError } from './gemini.js';

export const openrouterProvider = {
  name: 'openrouter',

  async generatePlan({ system, user, schema, image, apiKey, model: modelOverride, timeoutMs = 45000, signal, temperature = 0.2, maxOutputTokens = 2048 }) {
    const key = apiKey || process.env.OPENROUTER_API_KEY;
    if (!key) throw Object.assign(new Error('No Openrouter key: set it in the app settings or OPENROUTER_API_KEY'), { code: 'no_key' });

    const model = modelOverride || process.env.OPENROUTER_MODEL || 'google/gemini-2.5-flash';
    const userContent = image && image.data
      ? [{ type: 'text', text: user }, { type: 'image_url', image_url: { url: `data:${image.mime || 'image/jpeg'};base64,${image.data}` } }]
      : user;
    const base = (process.env.OPENROUTER_BASE_URL || 'https://openrouter.ai/api/v1').replace(/\/$/, '');

    const schemaHint = `\n\nReturn JSON that validates against this JSON Schema:\n${JSON.stringify(schema)}`;

    const headers = {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${key}`,
    };
    if (process.env.OPENROUTER_SITE_URL) headers['HTTP-Referer'] = process.env.OPENROUTER_SITE_URL;
    if (process.env.OPENROUTER_APP_NAME) headers['X-Title'] = process.env.OPENROUTER_APP_NAME;

    const body = {
      model,
      temperature,
      max_tokens: maxOutputTokens,
      messages: [
        { role: 'system', content: system + schemaHint },
        { role: 'user', content: userContent },
      ],
      response_format: { type: 'json_object' },
    };

    const res = await fetchWithTimeout(`${base}/chat/completions`, {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    }, timeoutMs, signal);

    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw providerError('openrouter', res.status, data);

    const choice = data?.choices?.[0];
    const text = choice?.message?.content || '';
    if (!text) {
      throw Object.assign(new Error('OpenRouter returned an empty response'), {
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
