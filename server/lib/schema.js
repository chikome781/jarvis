import { ACTIONS, ACTION_NAMES } from './actions.js';

/**
 * Builds the JSON Schema the model must answer with.
 *
 * Two shapes are produced from the same table:
 *   - `planSchema()`  — a full plan (used on the first turn of a command)
 *   - `stepSchema()`  — a single next step (used on continuation turns, which
 *                       keeps each model call small and fast)
 *
 * Gemini takes this natively as `responseSchema`; OpenAI as
 * `response_format.json_schema`; OpenRouter only supports `json_object`, so
 * there the schema is embedded in the prompt and validate.js does the work.
 */

/**
 * Every parameter any action takes, as one flat set of optional properties.
 * An empty `properties` object made Gemini return `params: {}` for every step
 * (verified live), so the union is what lets the model fill parameters at all.
 * validate.js then drops any key that does not belong to the chosen action.
 */
export function paramUnion() {
  const out = {};
  for (const name of ACTION_NAMES) {
    for (const [key, p] of Object.entries(ACTIONS[name].params)) {
      if (out[key]) continue;
      const type = p.type === 'enum' ? 'string' : p.type;
      out[key] = { type, description: p.desc };
    }
  }
  return out;
}

function stepObject() {
  const props = {
    action: { type: 'string', enum: ACTION_NAMES, description: 'The action to perform.' },
    params: {
      type: 'object',
      description: 'Parameters for the action. Fill only the keys that action uses (see the action catalogue).',
      properties: paramUnion(),
      additionalProperties: false,
    },
    say: { type: 'string', description: 'Optional short sentence to speak before this step.' },
    confirm_before: {
      type: 'boolean',
      description: 'Set true to make the device ask the user before running this step (payments, sending, deleting).',
    },
  };
  return {
    type: 'object',
    properties: props,
    required: ['action'],
    additionalProperties: false,
  };
}

export function planSchema() {
  return {
    type: 'object',
    properties: {
      speech: {
        type: 'string',
        description: 'What to say to the user now, in their language. One or two sentences.',
      },
      steps: {
        type: 'array',
        description: 'Ordered steps. Keep it short: 1-6 steps, then observe and continue.',
        items: stepObject(),
        minItems: 1,
        maxItems: 12,
      },
      needs_user: {
        type: 'boolean',
        description: 'True when you cannot continue without an answer from the user.',
      },
      done: {
        type: 'boolean',
        description: 'True when the whole task is finished and no further step is needed.',
      },
    },
    required: ['speech', 'steps'],
    additionalProperties: false,
  };
}

export function stepSchema() {
  return {
    type: 'object',
    properties: {
      speech: { type: 'string', description: 'What to say now, in the user\'s language.' },
      step: stepObject(),
      done: { type: 'boolean', description: 'True when the task is finished.' },
      needs_user: { type: 'boolean', description: 'True when you need an answer from the user.' },
    },
    required: ['speech'],
    additionalProperties: false,
  };
}

/** Compact per-action parameter reference for prompts that cannot take a schema. */
export function paramReference() {
  return ACTION_NAMES.map((name) => {
    const a = ACTIONS[name];
    const keys = Object.keys(a.params);
    if (keys.length === 0) return `${name}: {}`;
    const body = keys
      .map((k) => {
        const p = a.params[k];
        const t = p.type === 'enum' ? p.values.map((v) => `"${v}"`).join('|') : p.type;
        return `"${k}": ${t}${p.required ? '' : ' (optional)'}`;
      })
      .join(', ');
    return `${name}: { ${body} }`;
  }).join('\n');
}
