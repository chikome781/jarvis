import { ACTIONS, ALWAYS_CONFIRM } from './actions.js';

/**
 * Server-side validation of whatever the model returned.
 *
 * The model is not trusted. This module:
 *   - drops unknown actions and unknown parameters
 *   - coerces numbers/booleans that arrived as strings
 *   - enforces enums and numeric ranges
 *   - rejects a step that is missing a required parameter
 *   - forces confirm_before on risky actions
 *   - caps the number of steps
 *
 * It returns { plan, dropped } so the caller can log what was thrown away
 * instead of silently changing the model's intent.
 */

const MAX_STEPS = 12;
const CLAIMS_SUCCESS_RE = /(انجام شد|ارسال شد|فرستادم|فرستاده شد|فرستاده‌شد|تایپ کردم|نوشتم|زدم|ثبت شد|\bdone\b|\bsent\b|completed|successfully)/i;

function coerce(value, spec) {
  if (value === null || value === undefined) return undefined;

  if (spec.type === 'number') {
    const n = typeof value === 'number' ? value : Number(String(value).replace(/[^\d.-]/g, ''));
    if (!Number.isFinite(n)) return undefined;
    let out = n;
    if (typeof spec.min === 'number' && out < spec.min) out = spec.min;
    if (typeof spec.max === 'number' && out > spec.max) out = spec.max;
    return out;
  }

  if (spec.type === 'boolean') {
    if (typeof value === 'boolean') return value;
    const s = String(value).toLowerCase().trim();
    if (['true', '1', 'yes', 'on'].includes(s)) return true;
    if (['false', '0', 'no', 'off'].includes(s)) return false;
    return undefined;
  }

  if (spec.type === 'enum') {
    const s = String(value).trim();
    const hit = spec.values.find((v) => v.toLowerCase() === s.toLowerCase());
    return hit;
  }

  // string
  const s = String(value);
  return s.length > 4000 ? s.slice(0, 4000) : s;
}

/**
 * @param {any} raw  the parsed model output
 * @returns {{ plan: {speech: string, steps: object[], needs_user: boolean, done: boolean}, dropped: string[] }}
 */
export function validatePlan(raw, observation = null) {
  const dropped = [];
  const out = {
    speech: typeof raw?.speech === 'string' ? raw.speech.slice(0, 1200) : '',
    steps: [],
    needs_user: raw?.needs_user === true,
    done: raw?.done === true,
  };

  const steps = Array.isArray(raw?.steps) ? raw.steps : [];
  if (steps.length > MAX_STEPS) {
    dropped.push(`truncated ${steps.length - MAX_STEPS} extra steps`);
  }

  for (const step of steps.slice(0, MAX_STEPS)) {
    const clean = validateStep(step, dropped);
    if (clean) out.steps.push(clean);
  }

  enforceVerification(out, dropped);

  const finishStep = out.steps.find((s) => s.action === 'finish');
  const claimedText = `${out.speech} ${finishStep?.params?.summary || ''}`;
  if (observation?.alert && (out.done || finishStep) && CLAIMS_SUCCESS_RE.test(claimedText)) {
    dropped.push('rejected success claim while ALERT is visible on screen');
    out.steps = [{ action: 'read_screen', params: {}, confirm_before: false }];
    out.done = false;
    out.speech = '';
    out.verify_pending = true;
  }

  if (out.steps.length === 0 && !out.done && !out.needs_user) {
    // A plan with nothing runnable is a failure, not a success.
    out.done = true;
    if (!out.speech) out.speech = 'نتوانستم این کار را انجام دهم.';
  }

  return { plan: out, dropped };
}

/** Actions that only look; everything else changes the phone. */
export const PASSIVE = new Set([
  'read_screen', 'screenshot', 'wait', 'get_device_state', 'get_battery', 'list_apps', 'list_files',
  'speak', 'notify', 'ask_user', 'pause_for_user', 'finish', 'copy_to_clipboard',
]);

/** Actions that are harmless navigation/UI operations - NEVER require confirmation. */
export const HARMLESS = new Set([
  'back', 'home', 'recents', 'close_all_apps', 'open_app', 'open_settings_page',
  'read_screen', 'scroll', 'swipe', 'wait', 'tap_text', 'type_text',
  'submit', 'clear_text', 'open_url', 'open_profile', 'list_apps',
  'open_notifications', 'open_quick_settings', 'screenshot', 'tap_xy',
  'long_press_text', 'long_press_xy', 'press_key', 'get_device_state',
  'get_battery', 'list_files', 'copy_to_clipboard', 'share_text',
  'media_control', 'record_audio', 'download_file', 'download_audio',
  'open_contact', 'set_alarm', 'set_timer', 'add_calendar_event',
  'set_setting', 'set_ringtone', 'toggle', 'list_apps', 'list_files',
  'move_file', 'copy_file', 'rename_file', 'create_folder',
  'x_search', 'speak', 'notify', 'ask_user', 'pause_for_user', 'finish',
]);

/**
 * v3.3 verification rule. A `finish` / done=true in the same batch as
 * state-changing steps is a guess: the model has not seen what those steps
 * did (Samsung's "Their phone number isn't valid" dialog). Convert it into:
 * run the steps, then read_screen, and ask again. The premature claim is not
 * spoken. Returns true when it converted.
 */
export function enforceVerification(out, dropped = []) {
  const acts = out.steps.some((s) => !PASSIVE.has(s.action));
  const finishes = out.steps.some((s) => s.action === 'finish');
  if (!acts || !(finishes || out.done)) return false;
  out.steps = out.steps.filter((s) => s.action !== 'finish');
  if (out.steps.at(-1)?.action !== 'read_screen') out.steps.push({ action: 'read_screen', params: {}, confirm_before: false });
  out.done = false;
  out.speech = '';
  out.verify_pending = true;
  dropped.push('finish/done batched with state-changing steps: replaced by read_screen (verify before claiming success)');
  return true;
}

/** Validates one step. Returns null when the step cannot be run. */
export function validateStep(step, dropped = []) {
  if (!step || typeof step !== 'object') {
    dropped.push('step is not an object');
    return null;
  }
  const name = String(step.action || '').trim();
  const spec = ACTIONS[name];
  if (!spec) {
    dropped.push(`unknown action "${name}"`);
    return null;
  }

  const rawParams = step.params && typeof step.params === 'object' ? step.params : {};
  const params = {};

  for (const [key, pSpec] of Object.entries(spec.params)) {
    const value = coerce(rawParams[key], pSpec);
    if (value === undefined) {
      if (pSpec.required) {
        dropped.push(`${name}: missing required "${key}"`);
        return null;
      }
      continue;
    }
    params[key] = value;
  }

  for (const key of Object.keys(rawParams)) {
    if (!(key in spec.params)) dropped.push(`${name}: dropped unknown param "${key}"`);
  }

  if (name === 'open_url' && typeof params.url === 'string' && !/^https:\/\//i.test(params.url.trim())) {
    dropped.push(`open_url: rejected non-https url "${params.url}"`);
    return null;
  }

  const clean = { action: name, params };
  if (typeof step.say === 'string' && step.say.trim()) clean.say = step.say.slice(0, 400);

  const wantsConfirm = step.confirm_before === true;
  // Harmless navigation/UI actions never need confirmation, even if LLM says so.
  if (HARMLESS.has(name)) {
    clean.confirm_before = false;
  } else {
    clean.confirm_before = wantsConfirm || ALWAYS_CONFIRM.has(name) || spec.risk === 'high';
  }

  return clean;
}

/** Validates a single-step continuation response. */
export function validateStepResponse(raw, observation = null) {
  const dropped = [];
  const out = {
    speech: typeof raw?.speech === 'string' ? raw.speech.slice(0, 1200) : '',
    step: null,
    done: raw?.done === true,
    needs_user: raw?.needs_user === true,
  };
  // Accept both shapes. The schema asks for a singular `step`, but models
  // routinely answer with a one-element `steps` array (the shape they used in
  // plan mode). Rejecting that would silently end the task, so we take either.
  const candidate = raw?.step
    ?? (Array.isArray(raw?.steps) ? raw.steps[0] : null);
  if (candidate) out.step = validateStep(candidate, dropped);
  if (out.step && out.done && !PASSIVE.has(out.step.action)) {
    const tmp = { steps: [out.step], done: true, speech: out.speech };
    enforceVerification(tmp, dropped);
    out.steps = tmp.steps;
    out.step = null;
    out.done = false;
    out.speech = '';
    out.verify_pending = true;
  }
  const claimedText = `${out.speech} ${out.step?.action === 'finish' ? (out.step.params?.summary || '') : ''}`;
  if (observation?.alert && (out.done || out.step?.action === 'finish') && CLAIMS_SUCCESS_RE.test(claimedText)) {
    dropped.push('rejected success claim while ALERT is visible on screen');
    out.steps = [{ action: 'read_screen', params: {}, confirm_before: false }];
    out.step = null;
    out.done = false;
    out.speech = '';
    out.verify_pending = true;
  }
  if (!out.step && !(out.steps && out.steps.length) && !out.done && !out.needs_user) out.done = true;
  return { plan: out, dropped };
}
