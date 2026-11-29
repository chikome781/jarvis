import { handleConverse } from '../lib/handler.js';

/** POST /api/converse — one spoken turn: chat reply or a phone task to run. */
export default async function handler(req, res) {
  return handleConverse(req, res);
}
