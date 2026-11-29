import { handleTts } from '../lib/handler.js';

/** POST /api/tts — Persian speech (WAV) for phones without a Persian TTS voice. */
export default async function handler(req, res) {
  return handleTts(req, res);
}
