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
export function validatePlan(raw) {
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

  if (out.steps.length === 0 && !out.done && !out.needs_user) {
    // A plan with nothing runnable is a failure, not a success.
    out.done = true;
    if (!out.speech) out.speech = 'نتوانستم این کار را انجام دهم.';
  }

  return { plan: out, dropped };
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

  const clean = { action: name, params };
  if (typeof step.say === 'string' && step.say.trim()) clean.say = step.say.slice(0, 400);

  const wantsConfirm = step.confirm_before === true;
  clean.confirm_before = wantsConfirm || ALWAYS_CONFIRM.has(name) || spec.risk === 'high';

  return clean;
}

/** Validates a single-step continuation response. */
export function validateStepResponse(raw) {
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
  if (!out.step && !out.done && !out.needs_user) out.done = true;
  return { plan: out, dropped };
}
