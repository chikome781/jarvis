/**
 * Structured logging with a correlation id.
 *
 * Every request gets an id that is returned to the phone in the
 * `X-Request-Id` header and printed on every log line for that request, so
 * "why did this command fail" can be answered from the server logs alone.
 *
 * Nothing the user said is logged by default (privacy). Set
 * JARVIS_LOG_UTTERANCES=1 to include it while debugging.
 */

export function newRequestId() {
  return Math.random().toString(36).slice(2, 10) + Date.now().toString(36).slice(-4);
}

export function log(level, event, fields = {}) {
  const line = {
    ts: new Date().toISOString(),
    level,
    event,
    ...fields,
  };
  const text = JSON.stringify(line);
  if (level === 'error') console.error(text);
  else console.log(text);
}

export function logUtterance(requestId, utterance) {
  if (process.env.JARVIS_LOG_UTTERANCES === '1') {
    log('info', 'utterance', { requestId, utterance });
  }
}
