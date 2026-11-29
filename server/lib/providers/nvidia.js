/**
 * NVIDIA build API (v3.2): OpenAI-compatible, used for fast text turns.
 * Default model: Nemotron 3 Nano Omni with thinking off (about 0.6-0.9 s).
 */
import { fetchWithTimeout, parseJson, providerError } from './gemini.js';

export const nvidiaProvider = {
  name: 'nvidia',

  async generatePlan({ system, user, schema, image, apiKey, model: modelOverride, timeoutMs = 8000, signal, temperature = 0.4, maxOutputTokens = 1024 }) {
    const key = apiKey || process.env.NVIDIA_API_KEY;
    if (!key) throw Object.assign(new Error('No NVIDIA key: set NVIDIA_API_KEY'), { code: 'no_key' });
    const model = modelOverride || process.env.NVIDIA_MODEL || 'nvidia/nemotron-3-nano-omni-30b-a3b-reasoning';
    const base = (process.env.NVIDIA_BASE_URL || 'https://integrate.api.nvidia.com/v1').replace(/\/$/, '');
    const userContent = image && image.data
      ? [{ type: 'text', text: user }, { type: 'image_url', image_url: { url: `data:${image.mime || 'image/jpeg'};base64,${image.data}` } }]
      : user;
    const thinking = process.env.NVIDIA_THINKING === '1';
    const body = {
      model,
      temperature,
      max_tokens: thinking ? maxOutputTokens + 1024 : maxOutputTokens,
      messages: [
        { role: 'system', content: schema ? `${system}\n\nReply with ONE JSON object only that matches this JSON schema:\n${JSON.stringify(schema)}` : system },
        { role: 'user', content: typeof userContent === 'string' ? `${userContent}\n\n(Output: the JSON object only.)` : userContent },
      ],
      chat_template_kwargs: { enable_thinking: thinking },
      ...(thinking ? { reasoning_budget: Number(process.env.NVIDIA_REASONING_BUDGET || 600) } : {}),
    };
    const res = await fetchWithTimeout(`${base}/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${key}` },
      body: JSON.stringify(body),
    }, timeoutMs, signal);
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw providerError('nvidia', res.status, data);
    const choice = data?.choices?.[0];
    let text = choice?.message?.content || '';
    if (!text) throw Object.assign(new Error('NVIDIA returned an empty response'), { code: 'empty_response', finishReason: choice?.finish_reason });
    const a = text.indexOf('{'); const b = text.lastIndexOf('}');
    if (a >= 0 && b > a) text = text.slice(a, b + 1);
    return { json: parseJson(text), usage: data?.usage || {}, finishReason: choice?.finish_reason || 'stop', model };
  },
};
