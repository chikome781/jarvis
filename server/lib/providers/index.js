/**
 * Provider abstraction.
 *
 * Every provider exposes exactly one function with the same signature:
 *
 *   generatePlan({ system, user, schema, timeoutMs, signal })
 *     -> { json: object, usage: object, finishReason: string, model: string }
 *
 * The rest of the server (auth, validation, prompt, limits) never knows which
 * provider is in use. Adding a provider means adding one file here.
 */

import { geminiProvider } from './gemini.js';
import { openaiProvider } from './openai.js';
import { openrouterProvider } from './openrouter.js';
import { nvidiaProvider } from './nvidia.js';

const REGISTRY = {
  gemini: geminiProvider,
  openai: openaiProvider,
  openrouter: openrouterProvider,
  nvidia: nvidiaProvider,
};

export const PROVIDER_NAMES = Object.keys(REGISTRY);

export function getProvider(name = process.env.AI_PROVIDER || 'gemini') {
  const key = String(name).toLowerCase().trim();
  const provider = REGISTRY[key];
  if (!provider) {
    const err = new Error(`Unknown AI_PROVIDER "${name}". Use one of: ${PROVIDER_NAMES.join(', ')}`);
    err.code = 'bad_provider';
    throw err;
  }
  return provider;
}

/** Which env var holds the key for a provider — used by /api/health. */
export function keyEnvFor(name) {
  switch (String(name).toLowerCase()) {
    case 'openai': return 'OPENAI_API_KEY';
    case 'openrouter': return 'OPENROUTER_API_KEY';
    case 'nvidia': return 'NVIDIA_API_KEY';
    default: return 'GEMINI_API_KEY';
  }
}

export function isConfigured(name = process.env.AI_PROVIDER || 'gemini') {
  const env = keyEnvFor(name);
  if (env === 'GEMINI_API_KEY' && process.env.KAGGLE_API_TOKEN && process.env.KAGGLE_API_TOKEN.trim()) return true;
  return Boolean(process.env[env] && process.env[env].trim());
}
