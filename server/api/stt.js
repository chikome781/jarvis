import { handleStt } from '../lib/handler.js';

/** POST /api/stt — Persian-first speech recognition (Gemini) for audio recorded on the phone. */
export default async function handler(req, res) {
  return handleStt(req, res);
}
