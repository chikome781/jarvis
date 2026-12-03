import { authenticate, isAuthConfigured } from './auth.js';
import { checkRateLimit } from './ratelimit.js';
import { getProvider, isConfigured, keyEnvFor, PROVIDER_NAMES } from './providers/index.js';
import { systemPrompt, stepPrompt } from './prompt.js';
import { planSchema, stepSchema } from './schema.js';
import { validatePlan, validateStepResponse } from './validate.js';
import { newRequestId, log, logUtterance } from './log.js';
import { conversePrompt, converseSchema, buildConverseUser, validateConverse, detectGoodbye, salvageConverse, isWakeName, normalizeSessionState } from './converse.js';
import { synthesize, MAX_TTS_CHARS, ttsModels } from './tts.js';
import { geminiProvider } from './providers/gemini.js';
import { readAudio, isSilent, sttPrompt, sttSchema, converseAudioPrompt, converseAudioUser, cleanTranscript, normLang } from './stt.js';

/**
 * The HTTP layer, framework-free so it runs identically on Vercel Functions,
 * on `node local.js`, and in the test suite.
 */

const MAX_BODY_BYTES = 6 * 1024 * 1024; // screenshots are base64 and can be large
const MAX_HISTORY_TURNS = 12;

function json(res, status, body, extraHeaders = {}) {
  const payload = JSON.stringify(body);
  res.statusCode = status;
  res.setHeader('Content-Type', 'application/json; charset=utf-8');
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  for (const [k, v] of Object.entries(extraHeaders)) res.setHeader(k, v);
  res.end(payload);
}

function corsHeaders(req) {
  const allowed = (process.env.ALLOWED_ORIGINS || '')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
  if (allowed.length === 0) return {};
  const origin = req.headers?.origin;
  if (origin && allowed.includes(origin)) {
    return {
      'Access-Control-Allow-Origin': origin,
      'Access-Control-Allow-Headers': 'Authorization, Content-Type, X-AI-Provider, X-AI-Key, X-AI-Model',
      'Access-Control-Allow-Methods': 'POST, GET, OPTIONS',
      Vary: 'Origin',
    };
  }
  return {};
}

async function readBody(req) {
  if (req.body && typeof req.body === 'object') return req.body;
  if (typeof req.body === 'string') return JSON.parse(req.body || '{}');

  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) {
      throw Object.assign(new Error('Request body too large'), { code: 'too_large', status: 413 });
    }
    chunks.push(chunk);
  }
  const text = Buffer.concat(chunks).toString('utf8');
  return text ? JSON.parse(text) : {};
}

function sanitizeHistory(history) {
  if (!Array.isArray(history)) return [];
  return history
    .filter((t) => t && (t.role === 'user' || t.role === 'assistant') && typeof t.content === 'string')
    .slice(-MAX_HISTORY_TURNS)
    .map((t) => ({ role: t.role, content: t.content.slice(0, 2000) }));
}

export function buildUserMessage({ utterance, observation, history, mode }) {
  const parts = [];

  if (history.length) {
    parts.push('## Earlier in this conversation');
    for (const turn of history) {
      parts.push(`${turn.role === 'user' ? 'User' : 'Jarvis'}: ${turn.content}`);
    }
    parts.push('');
  }

  if (mode === 'step') {
    parts.push('## What has happened since your last decision');
    if (observation) {
      parts.push(`Last action: ${observation.action || 'unknown'}`);
      parts.push(`Result: ${observation.ok === false ? 'FAILED' : 'OK'}`);
      if (observation.error) parts.push(`Error: ${observation.error}`);
      if (observation.alert) parts.push(`ALERT ON SCREEN: ${String(observation.alert).slice(0, 300)} (an error dialog/toast is showing: the task is NOT done; deal with it, e.g. tap its OK, fix the input, or tell the user)`);
      if (observation.fresh === true) parts.push('Screen: fresh (read by the phone AFTER the last action). Judge success only from it.');
      else if (observation.fresh === false) parts.push('Screen: could NOT be read after the last action. Do not claim success; read_screen first.');
      if (observation.data) parts.push(`Data:\n${String(observation.data).slice(0, 12000)}`);
    } else {
      parts.push('No observation was returned.');
    }
    parts.push('');
    parts.push('Decide the single next step, or finish.');
  } else {
    parts.push('## The user said');
    parts.push(utterance);
    if (observation) {
      parts.push('');
      parts.push('## Context from the device');
      if (observation.alert) parts.push(`ALERT ON SCREEN: ${String(observation.alert).slice(0, 300)}`);
      parts.push(String(observation.data || '').slice(0, 12000));
    }
  }

  return parts.join('\n');
}

function errorMessage(code, detail) {
  switch (code) {
    case 'rate_limited':
      return 'تعداد درخواست‌ها زیاد است. چند لحظه صبر کنید.';
    case 'bad_key':
      return 'کلید مدل روی سرور معتبر نیست. کلید را در تنظیمات سرور بررسی کنید.';
    case 'timeout':
      return 'پاسخ مدل دیر شد. دوباره تلاش کنید.';
    case 'no_key':
      return 'کلید مدل روی سرور تنظیم نشده است.';
    case 'bad_provider':
      return 'ارائه‌دهنده‌ی مدل روی سرور درست تنظیم نشده است.';
    case 'empty_response':
      return 'مدل پاسخ خالی داد. دوباره تلاش کنید.';
    case 'bad_json':
      return 'پاسخ مدل قابل خواندن نبود. دوباره تلاش کنید.';
    default:
      return detail ? `خطای سرور: ${detail}` : 'خطای ناشناخته در سرور.';
  }
}

export async function handlePlan(req, res) {
  const requestId = newRequestId();
  const started = Date.now();
  const cors = corsHeaders(req);

  if (req.method === 'OPTIONS') {
    res.statusCode = 204;
    for (const [k, v] of Object.entries(cors)) res.setHeader(k, v);
    res.end();
    return;
  }
  if (req.method !== 'POST') {
    json(res, 405, { error: 'method_not_allowed' }, { ...cors, 'X-Request-Id': requestId });
    return;
  }

  // 1. Auth — fail closed.
  if (!isAuthConfigured()) {
    log('error', 'misconfigured', { requestId, reason: 'JARVIS_DEVICE_TOKEN missing' });
    json(res, 500, { error: 'server_misconfigured', message: 'JARVIS_DEVICE_TOKEN is not set on the server.' },
      { ...cors, 'X-Request-Id': requestId });
    return;
  }
  const auth = authenticate(req);
  if (!auth.ok) {
    log('warn', 'auth_failed', { requestId, reason: auth.error });
    json(res, auth.status, { error: auth.error }, { ...cors, 'X-Request-Id': requestId });
    return;
  }

  // 2. Rate limit.
  const rl = await checkRateLimit(auth.tokenId);
  const rlHeaders = {
    'X-RateLimit-Limit': String(Number(process.env.RATE_LIMIT_PER_MIN || 30)),
    'X-RateLimit-Remaining': String(rl.remaining),
    'X-RateLimit-Reset': String(rl.reset),
    'X-RateLimit-Scope': rl.scope,
  };
  if (!rl.allowed) {
    log('warn', 'rate_limited', { requestId, tokenId: auth.tokenId });
    json(res, 429, { error: 'rate_limited', message: errorMessage('rate_limited') },
      { ...cors, ...rlHeaders, 'Retry-After': String(Math.max(1, rl.reset - Math.floor(Date.now() / 1000))), 'X-Request-Id': requestId });
    return;
  }

  // 3. Provider + key. The app may send its own key/provider/model in headers
  //    (entered in the app's Settings). They are used for this request only and
  //    never stored or logged. Without them the server's env vars are used.
  const sel = selectProvider(req);
  if (sel.error) {
    json(res, sel.status, { error: 'bad_provider', message: sel.error }, { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }
  const providerName = sel.providerName;
  if (!sel.apiKey && !isConfigured(providerName)) {
    log('error', 'misconfigured', { requestId, reason: `${keyEnvFor(providerName)} missing and no X-AI-Key` });
    json(res, 500, {
      error: 'server_misconfigured',
      message: `No API key for "${providerName}". Enter it in the app settings or set ${keyEnvFor(providerName)} on the server.`,
    }, { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }

  // 4. Body.
  let body;
  try {
    body = await readBody(req);
  } catch (err) {
    json(res, err.status || 400, { error: err.code || 'bad_request', message: 'Malformed request body.' },
      { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }

  const mode = body.mode === 'step' ? 'step' : 'plan';
  const utterance = typeof body.utterance === 'string' ? body.utterance.trim() : '';
  const maxChars = Number(process.env.MAX_UTTERANCE_CHARS || 2000);

  if (mode === 'plan' && !utterance) {
    json(res, 400, { error: 'missing_utterance' }, { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }
  if (utterance.length > maxChars) {
    json(res, 413, { error: 'utterance_too_long', max: maxChars }, { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }

  const locale = typeof body.locale === 'string' ? body.locale.slice(0, 12) : 'fa-IR';
  const iteration = Number.isFinite(body.iteration) ? Math.max(0, Math.min(200, body.iteration)) : 0;
  const maxIterations = Number(process.env.MAX_ITERATIONS || 40);
  const history = sanitizeHistory(body.history);
  const deviceState = body.deviceState && typeof body.deviceState === 'object' ? body.deviceState : null;
  const observation = body.observation && typeof body.observation === 'object' ? body.observation : null;

  let image = null;
  if (typeof body.screenImage === 'string' && body.screenImage.length > 100) {
    const mime = typeof body.screenImageMime === 'string' ? body.screenImageMime : 'image/jpeg';
    image = { mime, data: body.screenImage };
  }

  logUtterance(requestId, utterance);

  // 5. Call the model.
  let provider;
  // v3.2: screen tasks can use a stronger model than chat (PLAN_PROVIDER /
  // PLAN_MODEL), unless the app sent its own key.
  // v3.2 adaptive thinking: the first step of a task, and any step right after a
  // failure, goes to the strong model (PLAN_*); routine follow-up steps (tap,
  // scroll, type) go to the fast model (STEP_*), which falls back to the strong one.
  const lastTurn = history.length ? String(history[history.length - 1].content || '') : '';
  const needsThinking =
    iteration <= 1 ||
    Boolean(image) ||
    Boolean(observation?.alert) ||
    observation?.ok === false ||
    /FAILED|no effect|error|\[verify\]/i.test(lastTurn);
  const useFastStep =
    process.env.ENABLE_FAST_STEP === '1' &&
    !sel.apiKey &&
    !needsThinking &&
    process.env.STEP_PROVIDER;
  const planOverride = !sel.apiKey && process.env.PLAN_PROVIDER ? process.env.PLAN_PROVIDER : null;
  const planModel = planOverride ? (process.env.PLAN_MODEL || null) : sel.model;
  try {
    provider = getProvider(planOverride || providerName);
  } catch (err) {
    log('error', 'misconfigured', { requestId, reason: err.message });
    json(res, 500, { error: 'bad_provider', message: errorMessage('bad_provider') },
      { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }
  const system = mode === 'step'
    ? stepPrompt({ locale, deviceState, iteration, maxIterations })
    : systemPrompt({ locale, deviceState, iteration, maxIterations });
  const user = buildUserMessage({ utterance, observation, history, mode });
  const schema = mode === 'step' ? stepSchema() : planSchema();

  let result;
  if (useFastStep) {
    try {
      result = await getProvider(process.env.STEP_PROVIDER).generatePlan({
        system, user, schema: null, image, apiKey: null, model: process.env.STEP_MODEL || null,
        temperature: 0.2, maxOutputTokens: 1500,
        timeoutMs: Number(process.env.STEP_FAST_TIMEOUT_MS || 4000),
      });
      if (!result?.json || typeof result.json !== 'object') throw Object.assign(new Error('unusable'), { code: 'bad_json' });
    } catch (err) {
      log('warn', 'step_fast_fallback', { requestId, code: err.code || 'provider_error' });
      result = null;
    }
  }
  if (!result) try {
    result = await provider.generatePlan({
      system,
      user,
      schema,
      image,
      apiKey: sel.apiKey,
      model: planModel,
      timeoutMs: Number(process.env.MODEL_TIMEOUT_MS || 20000),
    }).catch(async (err) => {
      // The stronger plan model failed (empty/garbled reply, proxy hiccup):
      // answer with the default model instead of failing the step.
      if (!planOverride) throw err;
      log('warn', 'plan_model_fallback', { requestId, code: err.code || 'provider_error', detail: String(err.message).slice(0, 200) });
      return getProvider(providerName).generatePlan({
        system, user, schema, image, apiKey: null, model: null,
        timeoutMs: Number(process.env.MODEL_TIMEOUT_MS || 20000),
      });
    });
  } catch (err) {
    const code = err.code || 'provider_error';
    log('error', 'model_failed', { requestId, code, detail: err.message, ms: Date.now() - started });
    const status = code === 'rate_limited' ? 429 : code === 'timeout' ? 504 : 502;
    json(res, status, {
      error: code,
      message: errorMessage(code, err.message),
      requestId,
    }, { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
    return;
  }

  // 6. Validate.
  const { plan, dropped } = mode === 'step'
    ? validateStepResponse(result.json, observation)
    : validatePlan(result.json, observation);

  if (dropped.length) log('warn', 'plan_sanitized', { requestId, dropped });

  log('info', 'plan_ok', {
    requestId,
    mode,
    provider: providerName,
    model: result.model,
    steps: plan.steps ? plan.steps.length : plan.step ? 1 : 0,
    done: plan.done,
    needsUser: plan.needs_user,
    ms: Date.now() - started,
    tokens: result.usage?.total_tokens || result.usage?.totalTokenCount || null,
  });

  json(res, 200, {
    requestId,
    mode,
    speech: plan.speech,
    steps: plan.steps || (plan.step ? [plan.step] : []),
    needsUser: Boolean(plan.needs_user),
    done: Boolean(plan.done),
    verifyPending: Boolean(plan.verify_pending),
    provider: providerName,
    model: result.model,
    usage: result.usage || {},
    dropped,
  }, { ...cors, ...rlHeaders, 'X-Request-Id': requestId });
}

export async function handleHealth(req, res) {
  const requestId = newRequestId();
  const cors = corsHeaders(req);
  const sel = selectProvider(req);
  const providerName = sel.providerName || process.env.AI_PROVIDER || 'gemini';

  // Health is authenticated too, so a correct configuration reports success
  // (the v3 bug was an unauthenticated probe against a protected route).
  if (!isAuthConfigured()) {
    json(res, 500, { ok: false, error: 'server_misconfigured', detail: 'JARVIS_DEVICE_TOKEN missing' },
      { ...cors, 'X-Request-Id': requestId });
    return;
  }
  const auth = authenticate(req);
  if (!auth.ok) {
    json(res, auth.status, { ok: false, error: auth.error }, { ...cors, 'X-Request-Id': requestId });
    return;
  }

  let models;
  const wantModels = /[?&]models=1/.test(String(req.url || '')) || req.query?.models === '1';
  if (wantModels && providerName === 'gemini') models = await listGeminiModels(sel.apiKey);

  json(res, 200, {
    ok: true,
    ...(models ? { models } : {}),
    service: 'jarvis-bridge',
    version: '4.0.0',
    endpoints: ['/api/plan', '/api/converse', '/api/stt', '/api/tts', '/api/health'],
    tts_models: ttsModels(),
    provider: !sel.apiKey && process.env.CONVERSE_PROVIDER ? process.env.CONVERSE_PROVIDER : providerName,
    model: !sel.apiKey && process.env.CONVERSE_PROVIDER
      ? (process.env.CONVERSE_MODEL || 'nemotron-3-nano-omni-30b-a3b-reasoning')
      : (sel.model || process.env[`${providerName.toUpperCase()}_MODEL`] || null),
    routing: !sel.apiKey ? {
      chat: process.env.CONVERSE_PROVIDER || providerName,
      voice: 'gemini (kaggle)',
      task_first_step: process.env.PLAN_MODEL || providerName,
      task_routine_steps: (process.env.ENABLE_FAST_STEP === '1' && process.env.STEP_PROVIDER)
        ? process.env.STEP_PROVIDER
        : (process.env.PLAN_MODEL || providerName),
    } : undefined,
    key_configured: Boolean(sel.apiKey) || isConfigured(providerName),
    key_source: sel.apiKey ? 'app' : (isConfigured(providerName) ? 'server' : 'none'),
    token_required: true,
    audio_resolver: Boolean(process.env.AUDIO_RESOLVER_URL),
    rate_limit_scope: process.env.UPSTASH_REDIS_REST_URL ? 'global' : 'instance',
    time: new Date().toISOString(),
  }, { ...cors, 'X-Request-Id': requestId });
}


/**
 * Reads the optional per-request provider selection sent by the app:
 *   X-AI-Provider: gemini | openai | openrouter
 *   X-AI-Key:      the user's key (used for this call only, never stored/logged)
 *   X-AI-Model:    optional model id
 */
export function selectProvider(req) {
  const h = req.headers || {};
  const rawProvider = String(h['x-ai-provider'] || '').trim().toLowerCase();
  const apiKey = String(h['x-ai-key'] || '').trim() || null;
  const model = String(h['x-ai-model'] || '').trim().slice(0, 120) || null;
  const providerName = rawProvider || process.env.AI_PROVIDER || 'gemini';
  if (!PROVIDER_NAMES.includes(providerName)) {
    // A bad value from the app is a client error; a bad env var is a server one.
    return { status: rawProvider ? 400 : 500, error: `Unknown provider "${providerName}". Use one of: ${PROVIDER_NAMES.join(', ')}` };
  }
  if (apiKey && (apiKey.length < 10 || apiKey.length > 400 || /\s/.test(apiKey))) {
    return { status: 400, error: 'The API key sent by the app looks malformed.' };
  }
  return { providerName, apiKey, model };
}


/** Names only (never the key): lets the owner see which models the key can use. */
async function listGeminiModels(appKey) {
  const key = appKey || process.env.GEMINI_API_KEY;
  if (!key) return { error: 'no_key' };
  try {
    const base = process.env.GEMINI_ENDPOINT_OVERRIDE || 'https://generativelanguage.googleapis.com/v1beta/models';
    const r = await fetch(`${base}?pageSize=1000`, { headers: { 'x-goog-api-key': key } });
    const d = await r.json().catch(() => ({}));
    if (!r.ok) return { error: `HTTP ${r.status}` };
    return (d.models || []).map((m) => String(m.name || '').replace(/^models\//, ''));
  } catch (err) {
    return { error: err.message };
  }
}

/**
 * Shared front door for the v3 endpoints: method, fail-closed auth, rate
 * limit, provider selection, body. Returns null after answering on failure.
 */
async function preflight(req, res, { requestId, cors, needModelKey = true }) {
  if (req.method === 'OPTIONS') {
    res.statusCode = 204;
    for (const [k, v] of Object.entries(cors)) res.setHeader(k, v);
    res.end();
    return null;
  }
  const base = { ...cors, 'X-Request-Id': requestId };
  if (req.method !== 'POST') { json(res, 405, { error: 'method_not_allowed' }, base); return null; }
  if (!isAuthConfigured()) {
    log('error', 'misconfigured', { requestId, reason: 'JARVIS_DEVICE_TOKEN missing' });
    json(res, 500, { error: 'server_misconfigured', message: 'JARVIS_DEVICE_TOKEN is not set on the server.' }, base);
    return null;
  }
  const auth = authenticate(req);
  if (!auth.ok) {
    log('warn', 'auth_failed', { requestId, reason: auth.error });
    json(res, auth.status, { error: auth.error }, base);
    return null;
  }
  const rl = await checkRateLimit(auth.tokenId);
  const headers = {
    ...base,
    'X-RateLimit-Limit': String(Number(process.env.RATE_LIMIT_PER_MIN || 30)),
    'X-RateLimit-Remaining': String(rl.remaining),
    'X-RateLimit-Reset': String(rl.reset),
    'X-RateLimit-Scope': rl.scope,
  };
  if (!rl.allowed) {
    json(res, 429, { error: 'rate_limited', message: errorMessage('rate_limited') },
      { ...headers, 'Retry-After': String(Math.max(1, rl.reset - Math.floor(Date.now() / 1000))) });
    return null;
  }
  const sel = selectProvider(req);
  if (sel.error) { json(res, sel.status, { error: 'bad_provider', message: sel.error }, headers); return null; }
  if (needModelKey && !sel.apiKey && !isConfigured(sel.providerName)) {
    json(res, 500, { error: 'server_misconfigured', message: `No API key for "${sel.providerName}".` }, headers);
    return null;
  }
  let body;
  try {
    body = await readBody(req);
  } catch (err) {
    json(res, err.status || 400, { error: err.code || 'bad_request', message: 'Malformed request body.' }, headers);
    return null;
  }
  return { sel, headers, body: body && typeof body === 'object' ? body : {} };
}

/**
 * POST /api/converse — one turn of the hands-free conversation.
 * Request:  { utterance, history?: [{role, content}], locale?, userName? }
 * Response: { reply_text, intent: "chat"|"task", task_goal, end_conversation, ... }
 */
export async function handleConverse(req, res) {
  const requestId = newRequestId();
  const started = Date.now();
  const cors = corsHeaders(req);
  const pf = await preflight(req, res, { requestId, cors });
  if (!pf) return;
  const { sel, headers, body } = pf;

  const utterance = typeof body.utterance === 'string' ? body.utterance.trim() : '';
  const maxChars = Number(process.env.MAX_UTTERANCE_CHARS || 2000);
  const locale = typeof body.locale === 'string' ? body.locale.slice(0, 12) : 'fa-IR';
  const userName = typeof body.userName === 'string' && body.userName.trim() ? body.userName.trim().slice(0, 40) : 'عرفان';
  const rawHist = sanitizeHistory(body.history);
  const history = rawHist.slice(-6);
  const sessionState = normalizeSessionState(body.session_state || body.sessionState, rawHist);
  const replyLang = locale.startsWith('en') ? 'en' : 'fa';
  let image = null;
  if (typeof body.screenImage === 'string' && body.screenImage.length > 100) {
    const mime = typeof body.screenImageMime === 'string' ? body.screenImageMime : 'image/jpeg';
    image = { mime, data: body.screenImage };
  }

  // v3.1: the phone may send the recorded audio instead of text. Gemini
  // transcribes it and answers in the same call.
  const audio = readAudio(body);
  if (audio.error) { json(res, audio.status, { error: audio.error }, headers); return; }
  if (!utterance && audio.audio) {
    await converseFromAudio({ req, res, requestId, started, sel, headers, audio, locale, userName, history, sessionState, replyLang });
    return;
  }

  if (!utterance) { json(res, 400, { error: 'missing_utterance' }, headers); return; }
  if (utterance.length > maxChars) { json(res, 413, { error: 'utterance_too_long', max: maxChars }, headers); return; }
  logUtterance(requestId, utterance);

  // Fast path: a bare goodbye ends the session without a model call.
  if (isWakeName(utterance)) {
    json(res, 200, { requestId, mode: 'converse', reply_text: replyLang === 'en' ? 'Yes?' : 'بله؟', intent: 'chat', task_goal: '', end_conversation: false, provider: 'local', model: 'wake-rule' }, headers);
    return;
  }
  if (detectGoodbye(utterance)) {
    json(res, 200, {
      requestId, mode: 'converse', reply_text: `خدانگهدار ${userName}! هر وقت کارم داشتی صدام کن.`,
      intent: 'chat', task_goal: '', end_conversation: true, provider: 'local', model: 'goodbye-rule',
    }, headers);
    return;
  }

  let result;
  // v3.2: a fast text model for spoken turns (CONVERSE_PROVIDER), with the
  // default provider as the safety net when it is slow or fails.
  const fastName = !sel.apiKey && !image && process.env.CONVERSE_PROVIDER ? process.env.CONVERSE_PROVIDER : null;
  if (fastName) {
    try {
      const r = await getProvider(fastName).generatePlan({
        system: conversePrompt({ locale, userName }),
        user: buildConverseUser({ utterance, history, sessionState }),
        schema: null, apiKey: null, model: process.env.CONVERSE_MODEL || null,
        temperature: 0.4, maxOutputTokens: 600,
        timeoutMs: Number(process.env.CONVERSE_FAST_TIMEOUT_MS || 3500),
      });
      const j = r.json;
      if (j && typeof j === 'object' && (j.intent === 'task' ? j.task_goal : j.reply_text)) {
        // The fast model sometimes invents names/numbers when rewriting a task
        // («خجسته/عرفان», «علی احمدی»). For tasks the planner gets the user's own words.
        if (j.intent === 'task') j.task_goal = utterance.trim();
        result = r;
      }
      else throw Object.assign(new Error('fast model gave an unusable answer'), { code: 'bad_json' });
    } catch (err) {
      log('warn', 'converse_fast_fallback', { requestId, provider: fastName, code: err.code || 'provider_error', ms: Date.now() - started });
    }
  }
  const callModel = (timeoutMs) => getProvider(sel.providerName).generatePlan({
      system: conversePrompt({ locale, userName }),
      user: buildConverseUser({ utterance, history, sessionState }),
      // Free-form JSON (no constrained decoding) is the default: with a
      // responseSchema, flash-lite tends to loop inside task_goal.
      schema: useConverseSchema(req) ? converseSchema() : null,
      image,
      apiKey: sel.apiKey,
      model: sel.model,
      temperature: 0.4,
      maxOutputTokens: 600,
      timeoutMs,
    });
  // A spoken turn must feel instant: a short first attempt, then one retry.
  // (gemini-3.1-flash-lite occasionally stalls for 20 s+ or returns broken JSON.)
  const firstMs = Number(process.env.CONVERSE_TIMEOUT_MS || 9000);
  if (!result) try {
    try {
      result = await callModel(firstMs);
    } catch (err) {
      // A stall, a malformed or an empty answer is usually a one-off: ask once more.
      if (!['bad_json', 'empty_response', 'timeout'].includes(err.code)) throw err;
      const salvaged = err.code === 'bad_json' ? salvageConverse(err.raw) : null;
      if (salvaged && (salvaged.intent === 'chat' ? salvaged.reply_text : salvaged.task_goal)) {
        log('warn', 'converse_salvaged', { requestId });
        result = { json: salvaged, model: 'salvaged', usage: {} };
      } else {
        log('warn', 'converse_retry', { requestId, code: err.code });
        result = await callModel(Number(process.env.MODEL_TIMEOUT_MS || 15000));
      }
    }
  } catch (err) {
    const code = err.code || 'provider_error';
    log('error', 'converse_failed', { requestId, code, detail: err.message, ms: Date.now() - started });
    const status = code === 'rate_limited' ? 429 : code === 'timeout' ? 504 : 502;
    json(res, status, { error: code, message: errorMessage(code, err.message), detail: String(err.message || '').slice(0, 300), requestId }, headers);
    return;
  }
  const out = validateConverse(result.json, utterance, { replyLang, history, sessionState });
  log('info', 'converse_ok', { requestId, intent: out.intent, end: out.end_conversation, model: result.model, ms: Date.now() - started });
  json(res, 200, { requestId, mode: 'converse', ...out, provider: result.model && fastName && result.model === (process.env.CONVERSE_MODEL || 'nvidia/nemotron-3-nano-omni-30b-a3b-reasoning') ? fastName : sel.providerName, model: result.model, usage: result.usage || {} }, headers);
}

/**
 * POST /api/tts — Persian speech for phones without a Persian TTS voice.
 * Request: { text, voice?, locale? }  Response: audio/wav (16-bit mono PCM).
 * Always uses Gemini (the key on the server, or the app's key when the app's
 * provider is gemini).
 */
export async function handleTts(req, res) {
  const requestId = newRequestId();
  const started = Date.now();
  const cors = corsHeaders(req);
  const pf = await preflight(req, res, { requestId, cors, needModelKey: false });
  if (!pf) return;
  const { sel, headers, body } = pf;
  const text = typeof body.text === 'string' ? body.text.trim() : '';
  if (!text) { json(res, 400, { error: 'missing_text' }, headers); return; }
  if (text.length > MAX_TTS_CHARS) { json(res, 413, { error: 'text_too_long', max: MAX_TTS_CHARS }, headers); return; }
  const appGeminiKey = sel.providerName === 'gemini' ? sel.apiKey : null;
  if (!appGeminiKey && !(process.env.GEMINI_API_KEY || process.env.KAGGLE_API_TOKEN)) {
    json(res, 500, { error: 'server_misconfigured', message: 'TTS needs GEMINI_API_KEY on the server.' }, headers);
    return;
  }
  try {
    const out = await synthesize({
      text, voice: body.voice, apiKey: appGeminiKey, model: typeof body.model === 'string' ? body.model : null,
      locale: typeof body.locale === 'string' ? body.locale : 'fa-IR',
      timeoutMs: Number(process.env.TTS_TIMEOUT_MS || 40000),
    });
    log('info', 'tts_ok', { requestId, model: out.model, bytes: out.wav.length, ms: Date.now() - started });
    res.statusCode = 200;
    for (const [k, v] of Object.entries(headers)) res.setHeader(k, v);
    res.setHeader('Content-Type', 'audio/wav');
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-TTS-Model', out.model);
    res.setHeader('X-TTS-Voice', out.voice);
    res.setHeader('Content-Length', String(out.wav.length));
    res.end(out.wav);
  } catch (err) {
    const code = err.code || 'provider_error';
    log('error', 'tts_failed', { requestId, code, detail: err.message, ms: Date.now() - started });
    const status = code === 'rate_limited' ? 429 : code === 'timeout' ? 504 : 502;
    json(res, status, { error: code, message: errorMessage(code, err.message), detail: err.message, requestId }, headers);
  }
}

function useConverseSchema(req) {
  const h = String(req.headers?.['x-converse-schema'] || '').trim();
  if (h === '1') return true;
  if (h === '0') return false;
  return process.env.CONVERSE_SCHEMA === '1';
}


/** Gemini key + model for audio work: the app's key only when its provider is gemini. */
function audioModelFor(sel, kind) {
  const appKey = sel.providerName === 'gemini' ? sel.apiKey : null;
  const envModel = kind === 'stt' ? process.env.GEMINI_STT_MODEL : process.env.GEMINI_AUDIO_MODEL;
  const model = envModel || (sel.providerName === 'gemini' && sel.model) || process.env.GEMINI_MODEL || 'gemini-3.1-flash-lite';
  return { apiKey: appKey, model };
}

async function transcribe({ sel, audio, timeoutMs }) {
  const { apiKey, model } = audioModelFor(sel, 'stt');
  const r = await geminiProvider.generatePlan({
    system: sttPrompt(),
    user: 'Transcribe the attached audio.',
    schema: sttSchema(),
    image: { mime: audio.mime, data: audio.audio },
    apiKey, model, temperature: 0, maxOutputTokens: 600, timeoutMs,
  });
  const transcript = cleanTranscript(r.json?.transcript);
  return { transcript, lang: normLang(r.json?.lang, transcript), model: r.model };
}

async function converseFromAudio({ res, requestId, started, sel, headers, audio, locale, userName, history, sessionState = null, replyLang = 'fa' }) {
  if (!(sel.providerName === 'gemini' && sel.apiKey) && !(process.env.GEMINI_API_KEY || process.env.KAGGLE_API_TOKEN)) {
    json(res, 500, { error: 'server_misconfigured', message: 'Speech recognition needs GEMINI_API_KEY on the server.' }, headers);
    return;
  }
  if (isSilent(audio.audio)) {
    log('info', 'converse_audio_silent', { requestId });
    json(res, 200, { requestId, mode: 'converse', transcript: '', lang: '', empty: true, reply_text: '', intent: 'chat', task_goal: '', end_conversation: false, provider: 'local', model: 'vad' }, headers);
    return;
  }
  const { apiKey, model } = audioModelFor(sel, 'converse');
  const call = (timeoutMs) => geminiProvider.generatePlan({
    system: converseAudioPrompt({ locale, userName }),
    user: converseAudioUser({ history, sessionState }),
    schema: null,
    image: { mime: audio.mime, data: audio.audio },
    apiKey, model, temperature: 0.3, maxOutputTokens: 900, timeoutMs,
  });
  let result;
  try {
    try {
      result = await call(Number(process.env.CONVERSE_AUDIO_TIMEOUT_MS || 10000));
    } catch (err) {
      if (!['bad_json', 'empty_response', 'timeout'].includes(err.code)) throw err;
      const salvaged = err.code === 'bad_json' ? salvageConverse(err.raw) : null;
      const t = err.code === 'bad_json' ? /"transcript"\s*:\s*"((?:[^"\\]|\\.)*)"/.exec(String(err.raw || '')) : null;
      if (salvaged && t) {
        result = { json: { ...salvaged, transcript: JSON.parse(`"${t[1]}"`) }, model: 'salvaged' };
      } else {
        log('warn', 'converse_audio_retry', { requestId, code: err.code });
        result = await call(Number(process.env.MODEL_TIMEOUT_MS || 15000));
      }
    }
  } catch (err) {
    const code = err.code || 'provider_error';
    log('error', 'converse_audio_failed', { requestId, code, detail: err.message, ms: Date.now() - started });
    const status = code === 'rate_limited' ? 429 : code === 'timeout' ? 504 : 502;
    json(res, status, { error: code, message: errorMessage(code, err.message), detail: String(err.message || '').slice(0, 300), requestId }, headers);
    return;
  }
  const transcript = cleanTranscript(result.json?.transcript);
  const lang = normLang(result.json?.lang, transcript);
  logUtterance(requestId, transcript);
  if (!transcript) {
    log('info', 'converse_audio_empty', { requestId, ms: Date.now() - started });
    json(res, 200, { requestId, mode: 'converse', transcript: '', lang: '', empty: true, reply_text: '', intent: 'chat', task_goal: '', end_conversation: false, provider: 'gemini', model: result.model }, headers);
    return;
  }
  let out;
  if (detectGoodbye(transcript)) {
    out = { reply_text: lang === 'en' ? 'Bye! Call me anytime.' : `خدانگهدار ${userName}! هر وقت کارم داشتی صدام کن.`, intent: 'chat', task_goal: '', end_conversation: true };
  } else if (isWakeName(transcript)) {
    out = { reply_text: lang === 'en' ? 'Yes?' : 'بله؟', intent: 'chat', task_goal: '', end_conversation: false };
  } else {
    out = validateConverse(result.json, transcript, { replyLang, history, sessionState });
  }
  log('info', 'converse_audio_ok', { requestId, intent: out.intent, end: out.end_conversation, model: result.model, lang, ms: Date.now() - started });
  json(res, 200, { requestId, mode: 'converse', transcript, lang, empty: false, ...out, provider: 'gemini', model: result.model, usage: result.usage || {} }, headers);
}

/**
 * POST /api/stt — transcription only (yes/no answers, «وایسا» while a task
 * runs, the Android-recognizer fallback check).
 * Request: { audio: base64, audioMime? }  Response: { transcript, lang, empty }
 */
export async function handleStt(req, res) {
  const requestId = newRequestId();
  const started = Date.now();
  const cors = corsHeaders(req);
  const pf = await preflight(req, res, { requestId, cors, needModelKey: false });
  if (!pf) return;
  const { sel, headers, body } = pf;
  const audio = readAudio(body);
  if (audio.error) { json(res, audio.status, { error: audio.error }, headers); return; }
  if (!audio.audio) { json(res, 400, { error: 'missing_audio' }, headers); return; }
  if (!(sel.providerName === 'gemini' && sel.apiKey) && !(process.env.GEMINI_API_KEY || process.env.KAGGLE_API_TOKEN)) {
    json(res, 500, { error: 'server_misconfigured', message: 'Speech recognition needs GEMINI_API_KEY on the server.' }, headers);
    return;
  }
  if (isSilent(audio.audio)) {
    json(res, 200, { requestId, transcript: '', lang: '', empty: true, model: 'vad' }, headers);
    return;
  }
  try {
    let out;
    try {
      out = await transcribe({ sel, audio, timeoutMs: Number(process.env.STT_TIMEOUT_MS || 7000) });
    } catch (err) {
      if (!['bad_json', 'empty_response', 'timeout'].includes(err.code)) throw err;
      out = await transcribe({ sel, audio, timeoutMs: Number(process.env.MODEL_TIMEOUT_MS || 15000) });
    }
    log('info', 'stt_ok', { requestId, chars: out.transcript.length, lang: out.lang, model: out.model, ms: Date.now() - started });
    json(res, 200, { requestId, transcript: out.transcript, lang: out.lang, empty: !out.transcript, model: out.model }, headers);
  } catch (err) {
    const code = err.code || 'provider_error';
    log('error', 'stt_failed', { requestId, code, detail: err.message, ms: Date.now() - started });
    const status = code === 'rate_limited' ? 429 : code === 'timeout' ? 504 : 502;
    json(res, status, { error: code, message: errorMessage(code, err.message), detail: String(err.message || '').slice(0, 300), requestId }, headers);
  }
}
