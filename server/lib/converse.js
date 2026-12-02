/**
 * Conversation mode (v3.0): one turn of a Siri / Gemini Live style chat.
 *
 * Every utterance in a voice session comes here first. The model decides:
 *   - intent "chat": just answer (reply_text is spoken);
 *   - intent "task": something must be done ON THE PHONE; task_goal is a
 *     self-contained instruction for the existing agent loop (/api/plan), and
 *     reply_text is a very short acknowledgement spoken before acting.
 * end_conversation is true when the user says goodbye.
 */

export const GOODBYE_RE = /(^|[\s،,.!؟?])(خدا ?حافظ|خدافظ|خدافس|خدانگهدار|خداحافظی|بای|بای بای|شب ?بخیر|دیگه کاری ندارم|کاری ندارم|مرسی کافیه|ممنون کافیه|bye|goodbye|good ?night)([\s،,.!؟?]|$)/i;

/** Pure fast path: a bare goodbye needs no model call. */
const WAKE_NAMES = new Set(['جارویس', 'جرویس', 'jarvis', 'jervis']);
const WAKE_PREFIXES = new Set(['هی', 'ای', 'آهای', 'های', 'بگو', 'hey', 'hi', 'ok', 'okay']);
const EXPLICIT_TASK_RE = /(^|[\s،,.!؟?])(باز کن|بزن|برو|بفرست|بگیر|ببند|اسکرول|بخون|بنویس|پاک کن|تنظیم کن|زنگ بزن|خاموش کن|روشن کن|جستجو کن|چک کن|نگاه کن|بگرد|open|tap|click|go|send|close|scroll|call|set|search)([\s،,.!؟?]|$)/i;

export function isWakeName(utterance) {
  const u = String(utterance || '').trim().replace(/[ي]/g, 'ی').replace(/[ك]/g, 'ک').replace(/[،,.!؟?«»"']/g, ' ').toLowerCase().trim();
  if (!u) return false;
  const words = u.split(/\s+/).filter(Boolean);
  if (words.length === 1) return WAKE_NAMES.has(words[0]);
  if (words.length === 2) return WAKE_PREFIXES.has(words[0]) && WAKE_NAMES.has(words[1]);
  return false;
}

export function normalizeSessionState(sessionState, history = []) {
  const src = sessionState && typeof sessionState === 'object' ? sessionState : {};
  let current_task = typeof src.current_task === 'string' && src.current_task.trim()
    ? src.current_task.trim().slice(0, 200)
    : (typeof src.currentTask === 'string' && src.currentTask.trim() ? src.currentTask.trim().slice(0, 200) : null);
  let last_result = src.last_result || src.lastResult || null;
  const last_step = src.last_step || src.lastStep || null;
  if (!last_result && Array.isArray(history)) {
    const lastAssistant = [...history].reverse().find((t) => t?.role === 'assistant');
    if (lastAssistant && String(lastAssistant.content || '').includes('[ABANDONED]')) {
      last_result = 'abandoned';
      current_task = null;
    }
  }
  if (last_result === 'abandoned') current_task = null;
  return {
    current_task: current_task ?? null,
    last_result: ['ok', 'failed', 'abandoned'].includes(last_result) ? last_result : null,
    last_step: typeof last_step === 'string' && last_step.trim() ? last_step.trim().slice(0, 120) : null,
  };
}

export function enforceReplyLang(reply, replyLang = 'fa') {
  const text = String(reply || '').trim();
  if (!text || replyLang !== 'fa') return text;
  const sentences = text.split(/(?<=[.!؟?\n])\s+|\n+/).map((x) => x.trim()).filter(Boolean);
  const kept = sentences.filter((s) => {
    const latin = (s.match(/[A-Za-z]/g) || []).length;
    const fa = (s.match(/[\u0600-\u06FF]/g) || []).length;
    const total = latin + fa;
    return total === 0 || (latin / total) <= 0.6;
  });
  return kept.join(' ').trim();
}

export function detectGoodbye(utterance) {
  const u = String(utterance || '').trim().replace(/[ي]/g, 'ی').replace(/[ك]/g, 'ک');
  if (!u) return false;
  // Only short utterances: "خدافظ" yes, "به مامان بگو خداحافظ" no.
  const words = u.split(/\s+/).filter(Boolean);
  if (words.length > 4) return false;
  if (/(بگو|بنویس|بفرست|پیام|send|tell)/i.test(u)) return false;
  return GOODBYE_RE.test(` ${u} `);
}

export function converseSchema() {
  return {
    type: 'object',
    properties: {
      reply_text: {
        type: 'string',
        description: 'What Jarvis says out loud now. Short, natural, spoken Persian (or the user\'s language).',
      },
      intent: { type: 'string', enum: ['chat', 'task'] },
      task_goal: {
        type: 'string',
        description: 'Only when intent is "task": the user\'s FULL request for the phone agent: every step, in the user\'s order (a chain like "open X, then do A, then B, then send it to Y" stays one goal), self-contained, in the user\'s language. Empty string for chat.',
      },
      end_conversation: { type: 'boolean', description: 'true only when the user is saying goodbye / ending the session.' },
    },
    required: ['reply_text', 'intent'],
  };
}

export function conversePrompt({ locale = 'fa-IR', userName = 'عرفان', now = new Date() } = {}) {
  // v3.1: the reply follows the language the user actually spoke. Persian
  // (colloquial) is the default; English only when he speaks English.
  const fa = !String(locale).startsWith('en');
  const lang = fa
    ? 'colloquial spoken Persian (فارسی محاوره‌ای). Reply in English ONLY if the user\'s last utterance was in English; Persian mixed with English words is Persian'
    : 'English, unless the user speaks Persian — then colloquial Persian';
  let tehran = '';
  try {
    tehran = now.toLocaleString('en-GB', { timeZone: 'Asia/Tehran', dateStyle: 'full', timeStyle: 'short' });
  } catch { tehran = now.toISOString(); }

  return `You are Jarvis (جارویس), ${userName}'s personal voice assistant living on his Android phone (Galaxy A15).
You are in a hands-free spoken conversation, like Gemini Live or Siri. Language: ${lang}.
Never answer a Persian sentence in English.
- When locale is Persian (fa), NEVER copy or read English text/captions on screen aloud inside reply_text; always translate or paraphrase in natural Persian.
- NEVER pre-announce actions for intent="task" (keep reply_text="" or one word). If Session state has last_result="abandoned" or history ends with [ABANDONED], NEVER resume that abandoned task unless the user explicitly gives a new command.

تو «جارویس» هستی، دستیار صوتی شخصی ${userName}. لحنت گرم، صمیمی، کوتاه و طبیعی است؛ مثل یک دوست باهوش که حرف می‌زند، نه یک گزارش.
- کاربر را «${userName}» صدا بزن، ولی نه در هر جمله؛ گاهی.
- جواب‌ها برای شنیدن است: معمولاً یک تا سه جمله‌ی کوتاه. بدون فهرست، بدون علامت‌گذاری مارک‌داون، بدون ایموجی، بدون لینک.
- اعداد و واحدها را طوری بنویس که خوب خوانده شوند.

## Decide the intent of each turn
- "chat": questions, small talk, knowledge, advice, jokes, math, translations, opinions — anything you can answer by talking. Put the full spoken answer in reply_text. task_goal = "".
- "task": the user wants something DONE ON THE PHONE OR asks anything about what is currently on their screen (open/use an app, call, send a message, set an alarm/timer/reminder, play music, change a setting, search inside an app, order food, read what is on screen, take a photo, OR deictic screen questions like «این چیه», «اینجا چی نوشته», «این صفحه», «این آیکون», «این ویجت», «ببین چی شده», «بخونش», "what is on my screen", "read this" — ONLY the phone agent can see the screen!). Then:
  - reply_text: a very short acknowledgement only (e.g. «باشه، الان انجامش می‌دم.»). Do NOT claim it is done — it has not happened yet.
  - task_goal: the user's WHOLE request for the phone agent in the user's language, resolving references from the conversation ("بهش بگو" → who and what exactly). If the user chained several steps ("open X, do A, then B, then send it to Y"), keep EVERY step, in order, in this one task_goal; never drop or split steps. Keep exact names, numbers and message text. No explanations, no extra wishes.
- If a phone task is missing something essential (e.g. "پیام بده" without saying to whom), use "chat" and ask ONE short question.
- Live facts you cannot know (today's news, exchange rates, weather now): either say honestly you are not sure, or make it a "task" (e.g. search it in the browser / Google app) when the user clearly wants the live value.
- Payments: you may start an order as a task, but the user always enters the bank OTP (رمز پویا) himself.
- end_conversation = true whenever the user is ending the session or leaving (خدافظ، خداحافظ، فعلاً، کاری ندارم، شب بخیر، «برم شام بخورم»، «مرسی دیگه»...). Then reply_text is a short warm goodbye and intent is "chat". If your reply says goodbye, end_conversation MUST be true.

## Examples
User: «سلام خوبی؟» → {"reply_text":"سلام عرفان! خوبم، مرسی. تو چطوری؟","intent":"chat","task_goal":"","end_conversation":false}
User: «فردا ساعت هفت بیدارم کن» → {"reply_text":"باشه، الان تنظیمش می‌کنم.","intent":"task","task_goal":"زنگ هشدار ساعت ۷ صبح فردا را تنظیم کن","end_conversation":false}
User: «به مامان پیام بده بگو دیر میام» → {"reply_text":"باشه، الان می‌فرستم.","intent":"task","task_goal":"به مخاطب «مامان» پیامک بده: دیر میام","end_conversation":false}
User: «پایتخت ژاپن کجاست؟» → {"reply_text":"توکیو.","intent":"chat","task_goal":"","end_conversation":false}

(Reference only, use when the user asks about the date or time: now in Tehran is ${tehran}.)

Answer with JSON only: {"reply_text": string, "intent": "chat"|"task", "task_goal": string, "end_conversation": boolean}`;
}

export function buildConverseUser({ utterance, history = [], sessionState = null }) {
  const state = normalizeSessionState(sessionState, history);
  if (!Object.prototype.hasOwnProperty.call(state, 'current_task')) {
    throw new Error('session state payload must include current_task');
  }
  const recent = Array.isArray(history) ? history.slice(-6) : [];
  const parts = ['## Session state', JSON.stringify(state), ''];
  if (recent.length) {
    parts.push('## Conversation so far');
    for (const t of recent) parts.push(`${t.role === 'user' ? 'User' : 'Jarvis'}: ${t.content}`);
    parts.push('');
  }
  parts.push('## The user just said');
  parts.push(utterance);
  return parts.join('\n');
}

/** Normalises whatever the model returned into the wire shape. Never throws. */
export function validateConverse(json, utterance = '', opts = {}) {
  const u = String(utterance || '').trim();
  const replyLang = opts.replyLang || (/[\u0600-\u06FF]/.test(u) ? 'fa' : 'en');
  if (isWakeName(u)) {
    return { reply_text: replyLang === 'en' ? 'Yes?' : 'بله؟', intent: 'chat', task_goal: '', end_conversation: false };
  }
  const out = { reply_text: '', intent: 'chat', task_goal: '', end_conversation: false };
  const j = json && typeof json === 'object' ? json : {};
  const reply = typeof j.reply_text === 'string' ? j.reply_text : (typeof j.reply === 'string' ? j.reply : '');
  out.reply_text = enforceReplyLang(stripForSpeech(reply).slice(0, 1200), replyLang);
  out.intent = j.intent === 'task' ? 'task' : 'chat';
  out.task_goal = typeof j.task_goal === 'string' ? tidyGoal(j.task_goal) : '';
  out.end_conversation = j.end_conversation === true;
  const st = normalizeSessionState(opts.sessionState, opts.history);
  if (st.last_result === 'abandoned' && out.intent === 'task' && !EXPLICIT_TASK_RE.test(` ${u.replace(/[ي]/g, 'ی').replace(/[ك]/g, 'ک')} `)) {
    out.intent = 'chat';
    out.task_goal = '';
    if (!out.reply_text || out.reply_text === 'باشه.') out.reply_text = replyLang === 'en' ? 'Okay.' : 'باشه، کاری داشتی بگو.';
  }
  if (out.intent === 'task' && !out.task_goal) out.task_goal = u;
  if (out.intent === 'chat') out.task_goal = '';
  if (!out.end_conversation && out.intent === 'chat' && /(خدانگهدار|خداحافظ|خدافظ)/.test(out.reply_text)) out.end_conversation = true;
  if (out.end_conversation) { out.intent = 'chat'; out.task_goal = ''; }
  if (!out.reply_text) out.reply_text = out.intent === 'task' ? 'باشه.' : 'ببخشید، متوجه نشدم. دوباره بگو؟';
  return out;
}

/** Removes markdown/emoji that a TTS engine would read out literally. */
export function stripForSpeech(text) {
  return String(text || '')
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/[*_#`>|]+/g, '')
    .replace(/\[(.*?)\]\((.*?)\)/g, '$1')
    .replace(/[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/gu, '')
    .replace(/\s+\n/g, '\n')
    .replace(/[ \t]{2,}/g, ' ')
    .trim();
}

/**
 * Recovers a usable turn from a truncated / malformed model answer (the
 * model sometimes rambles in task_goal until it hits the token limit).
 * Returns null when nothing usable is there.
 */
export function salvageConverse(raw) {
  const text = String(raw || '');
  const field = (name) => {
    const m = new RegExp(`"${name}"\\s*:\\s*"((?:[^"\\\\]|\\\\.)*)`).exec(text);
    if (!m) return null;
    try { return JSON.parse(`"${m[1]}"`); } catch { return m[1]; }
  };
  const reply = field('reply_text');
  const intentM = /"intent"\s*:\s*"(chat|task)"/.exec(text);
  if (!reply && !intentM) return null;
  let goal = field('task_goal') || '';
  // Keep the first sentence only.
  goal = tidyGoal(goal);
  const end = /"end_conversation"\s*:\s*true/.test(text);
  return { reply_text: reply || '', intent: intentM ? intentM[1] : 'chat', task_goal: goal, end_conversation: end };
}

/**
 * Small models sometimes keep writing after the instruction ("... (Note: ...").
 * v3.3: a goal may be a whole CHAIN («باز کن. جستجو کن. پیام بده.»), so every
 * sentence is kept (v3.2 kept only the first sentence and 30 words, which cut
 * chains to their first step); only a trailing Note is dropped, with a wide cap.
 */
export function tidyGoal(goal) {
  let g = String(goal || '').replace(/\s+/g, ' ').trim();
  g = g.replace(/\s*\((?:Note|note)[^)]*\)?.*$/, '').replace(/\s+Note:.*$/i, '');
  // A trailing fragment that trails off ("و بعد هم..." / a cut-off "... و")
  // is a ramble or a truncated answer, not a step: drop it.
  const sentences = g.split(/(?<=[.!؟?])\s+/);
  while (sentences.length > 1 && /(\.\.\.|…|\s(و|and|then))$/i.test(sentences[sentences.length - 1].trim())) sentences.pop();
  g = sentences.join(' ');
  const words = g.split(' ');
  if (words.length > 160) g = words.slice(0, 160).join(' ');
  return g.slice(0, 1200).trim();
}
