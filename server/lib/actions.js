/**
 * The action vocabulary — the single source of truth for the whole system.
 *
 * Everything else is derived from this file:
 *   - the JSON schema the model must answer with (schema.js)
 *   - the system prompt that explains the tools to the model (prompt.js)
 *   - server-side validation of the model's plan (validate.js)
 *   - the confirmation gate for risky steps
 *
 * If an action is not in this table, the model cannot emit it and the server
 * will strip it. The Android executor implements exactly this list; the
 * `npm test` suite asserts that the Kotlin dispatcher covers every name here
 * (see test/parity.test.js) so the two halves cannot drift apart again.
 */

/** @typedef {'low'|'medium'|'high'} Risk */

const S = (desc, required = true) => ({ type: 'string', desc, required });
const N = (desc, required = true, extra = {}) => ({ type: 'number', desc, required, ...extra });
const B = (desc, required = false) => ({ type: 'boolean', desc, required });
const E = (desc, values, required = true) => ({ type: 'enum', desc, values, required });

/**
 * @type {Record<string, {
 *   desc: string,
 *   params: Record<string, object>,
 *   risk: Risk,
 *   observe?: boolean,
 *   group: string
 * }>}
 */
export const ACTIONS = {
  // ---------------------------------------------------------------- apps & navigation
  open_app: {
    group: 'apps',
    desc: 'Launch an installed app by its human name or package. Fuzzy matching is done on the device.',
    params: { app: S('App name as the user said it, e.g. "اینستاگرام" or "Instagram", or a package name.') },
    risk: 'low',
  },
  open_url: {
    group: 'apps',
    desc: 'Open a web page in the default browser. Only https:// URLs are accepted.',
    params: { url: S('Absolute https URL.') },
    risk: 'low',
  },
  open_profile: {
    group: 'apps',
    desc: 'Open a social profile page by platform and handle. Use this instead of guessing a URL.',
    params: {
      platform: E('Which network.', ['x', 'instagram', 'telegram', 'github', 'youtube', 'linkedin']),
      handle: S('Handle without the @ sign.'),
    },
    risk: 'low',
  },
  list_apps: {
    group: 'apps',
    desc: 'List launchable apps installed on the device. Use when you are unsure of an app name.',
    params: {},
    risk: 'low',
    observe: true,
  },
  close_all_apps: {
    group: 'apps',
    desc: 'Close all recent apps by opening the recents screen and tapping the "Close all" button.',
    params: {},
    risk: 'low',
  },
  back: { group: 'apps', desc: 'Press the system Back button.', params: {}, risk: 'low' },
  home: { group: 'apps', desc: 'Go to the home screen.', params: {}, risk: 'low' },
  recents: { group: 'apps', desc: 'Open the recent-apps switcher.', params: {}, risk: 'low' },
  open_notifications: { group: 'apps', desc: 'Pull down the Android notification shade.', params: {}, risk: 'low' },
  open_quick_settings: { group: 'apps', desc: 'Open the Android Quick Settings tiles panel.', params: {}, risk: 'low' },

  // ---------------------------------------------------------------- screen (eyes & hands)
  read_screen: {
    group: 'screen',
    desc: 'Read the current screen as a compact text tree of visible elements with their labels, ids and bounds. This is your primary way to see what is on screen. Call it before tapping anything you are not sure about, and again after a step that changes the screen.',
    params: {},
    risk: 'low',
    observe: true,
  },
  screenshot: {
    group: 'screen',
    desc: 'Capture the screen as an image so you can see pictures, posters, video frames and text drawn inside a canvas or WebView that read_screen cannot expose.',
    params: { full: B('Capture the whole scrollable page where the app supports it.') },
    risk: 'low',
    observe: true,
  },
  tap_text: {
    group: 'screen',
    desc: 'Tap the element whose visible text or content description matches. Prefer this over tap_xy.',
    params: {
      text: S('Exact or near-exact visible label of the target.'),
      index: N('Which match to tap when several share the label, 0-based. Default 0.', false, { min: 0 }),
    },
    risk: 'low',
  },
  tap_xy: {
    group: 'screen',
    desc: 'Tap raw screen coordinates. Use only when read_screen shows no labelled element (canvas, game, video).',
    params: { x: N('X in pixels.'), y: N('Y in pixels.') },
    risk: 'low',
  },
  long_press_text: {
    group: 'screen',
    desc: 'Long-press an element by its label.',
    params: { text: S('Visible label of the target.') },
    risk: 'low',
  },
  long_press_xy: {
    group: 'screen',
    desc: 'Long-press raw screen coordinates (e.g. a home-screen widget, unlabelled icon, voice-note button, or photo).',
    params: {
      x: N('X in pixels.'),
      y: N('Y in pixels.'),
      duration_ms: N('Hold duration in ms, 400-3000. Default 750.', false, { min: 400, max: 3000 }),
    },
    risk: 'low',
  },
  scroll: {
    group: 'screen',
    desc: 'Scroll the current screen. Prefers a semantic scroll action over a blind swipe.',
    params: {
      direction: E('Direction to move the content.', ['up', 'down', 'left', 'right']),
      amount: E('How far. Default one screen.', ['small', 'screen', 'large'], false),
    },
    risk: 'low',
  },
  swipe: {
    group: 'screen',
    desc: 'Raw swipe between two points, for gestures that are not a plain scroll.',
    params: {
      x1: N('Start X.'), y1: N('Start Y.'), x2: N('End X.'), y2: N('End Y.'),
      duration_ms: N('Gesture duration in ms, 100-2000. Default 300.', false, { min: 100, max: 2000 }),
    },
    risk: 'low',
  },
  type_text: {
    group: 'screen',
    desc: 'Replace the text of the focused (or target) text field (one fast set + check that the text landed). Always pass target when a screen has multiple fields (e.g. Recipient vs Message). Persian digits are converted to ASCII in phone/number/recipient fields. With submit=true it presses Enter and REPORTS FAILURE if nothing happened.',
    params: {
      text: S('The text to enter.'),
      submit: B('Press the IME action (search/send/go) after typing.'),
      target: S('Optional label/hint of which field to type into when several fields exist (e.g. "Recipient", "گیرنده", "Message", "Search").', false),
    },
    risk: 'low',
  },
  submit: {
    group: 'screen',
    desc: 'Press Enter/Search/Send for the focused text field and verify the screen changed: IME action, else the search/send button next to the field, else the keyboard\'s Enter key. Fails with "Enter had no effect" when nothing happened.',
    params: {},
    risk: 'low',
  },
  clear_text: {
    group: 'screen',
    desc: 'Empty the focused (or target) text field, INCLUDING recipient chips (e.g. a contact name in the To: box), and verify it is empty. Fails naming what is still there.',
    params: {
      target: S('Optional label/hint of which field to clear when several fields exist.', false),
    },
    risk: 'low',
  },
  press_key: {
    group: 'screen',
    desc: 'Press a hardware/soft key. "enter"/"search" = submit (verified).',
    params: { key: E('Key to press.', ['enter', 'back', 'home', 'search', 'delete', 'escape']) },
    risk: 'low',
  },
  wait: {
    group: 'screen',
    desc: 'Pause so the UI can settle before the next step. Prefer this over guessing.',
    params: { ms: N('Milliseconds, 200-10000.', true, { min: 200, max: 10000 }) },
    risk: 'low',
  },

  // ---------------------------------------------------------------- device state & settings
  get_device_state: {
    group: 'device',
    desc: 'Read the current device state: foreground app, screen on/off, ringer mode, battery, connectivity, DND, brightness.',
    params: {},
    risk: 'low',
    observe: true,
  },
  get_battery: {
    group: 'device',
    desc: 'Read battery level and charging state.',
    params: {},
    risk: 'low',
    observe: true,
  },
  set_setting: {
    group: 'device',
    desc: 'Change a system setting. Ringer accepts silent/vibrate/normal. Volume and brightness are 0-100.',
    params: {
      setting: E('Which setting.', ['ringer', 'media_volume', 'brightness', 'dnd']),
      value: S('silent|vibrate|normal for ringer, 0-100 for volume and brightness, on|off for dnd.'),
    },
    risk: 'medium',
  },
  set_ringtone: {
    group: 'device',
    desc: 'Set the default ringtone from a file already on the device.',
    params: { name: S('File name or title of the ringtone, e.g. "song.mp3".') },
    risk: 'medium',
  },
  toggle: {
    group: 'device',
    desc: 'Turn a radio or quick setting on or off. Some toggles open a system panel the user must confirm; report that honestly instead of claiming success.',
    params: {
      feature: E('What to toggle.', ['wifi', 'bluetooth', 'flashlight', 'airplane', 'dnd', 'mobile_data']),
      on: B('true to turn on, false to turn off.'),
    },
    risk: 'medium',
  },
  set_alarm: {
    group: 'device',
    desc: 'Create an alarm in the system clock app.',
    params: {
      hour: N('Hour 0-23.', true, { min: 0, max: 23 }),
      minute: N('Minute 0-59.', true, { min: 0, max: 59 }),
      label: S('Optional label.', false),
    },
    risk: 'low',
  },
  set_timer: {
    group: 'device',
    desc: 'Start a countdown timer in the system clock app.',
    params: { seconds: N('Duration in seconds.', true, { min: 1, max: 86400 }), label: S('Optional label.', false) },
    risk: 'low',
  },
  add_calendar_event: {
    group: 'device',
    desc: 'Open the calendar insert screen pre-filled. The user confirms the save.',
    params: {
      title: S('Event title.'),
      start_iso: S('Start time as ISO-8601, e.g. 2026-11-26T09:00:00.'),
      duration_min: N('Length in minutes. Default 60.', false, { min: 5, max: 1440 }),
      location: S('Optional location.', false),
    },
    risk: 'low',
  },
  copy_to_clipboard: {
    group: 'device',
    desc: 'Copy text to the clipboard.',
    params: { text: S('Text to copy.') },
    risk: 'low',
  },
  share_text: {
    group: 'device',
    desc: 'Open the system share sheet with text.',
    params: { text: S('Text to share.') },
    risk: 'low',
  },
  open_settings_page: {
    group: 'device',
    desc: 'Open a system settings page so the user can finish a change that apps are not allowed to make silently.',
    params: {
      page: E('Which page.', [
        'settings', 'wifi', 'bluetooth', 'accessibility', 'battery', 'app_info',
        'display', 'sound', 'location', 'data_usage', 'notification', 'default_apps',
        'language', 'apps', 'security',
      ]),
    },
    risk: 'low',
  },

  // ---------------------------------------------------------------- communication
  call: {
    group: 'comms',
    desc: 'Place a phone call to a contact by name or a number. The device resolves the name from the address book.',
    params: { contact: S('Contact name as the user said it, or a phone number.') },
    risk: 'high',
  },
  send_sms: {
    group: 'comms',
    desc: 'Send an SMS. Defaults to opening the composer so the user presses send; set send=true only when the user explicitly asked you to send it without review.',
    params: {
      contact: S('Contact name or phone number.'),
      message: S('Message body.'),
      send: B('true to send immediately, false/absent to open the composer.'),
    },
    risk: 'high',
  },
  send_whatsapp: {
    group: 'comms',
    desc: 'Open a WhatsApp chat with a contact, pre-filled with a message.',
    params: { contact: S('Contact name or phone number.'), message: S('Message body.') },
    risk: 'high',
  },
  whatsapp_call: {
    group: 'comms',
    desc: 'Start a WhatsApp voice or video call with a contact.',
    params: { contact: S('Contact name or phone number.'), video: B('true for a video call.') },
    risk: 'high',
  },
  send_email: {
    group: 'comms',
    desc: 'Open the mail composer pre-filled. The user presses send.',
    params: { to: S('Recipient address.'), subject: S('Subject line.'), body: S('Body text.') },
    risk: 'high',
  },
  open_contact: {
    group: 'comms',
    desc: 'Open a contact card by name.',
    params: { contact: S('Contact name.') },
    risk: 'low',
  },

  // ---------------------------------------------------------------- media
  media_control: {
    group: 'media',
    desc: 'Control whatever is currently playing.',
    params: { command: E('Transport command.', ['play', 'pause', 'toggle', 'next', 'previous', 'stop']) },
    risk: 'low',
  },
  record_audio: {
    group: 'media',
    desc: 'Record audio from the microphone for a fixed duration and save it to the device.',
    params: { duration_s: N('Seconds to record, 1-600.', true, { min: 1, max: 600 }) },
    risk: 'medium',
  },
  download_file: {
    group: 'media',
    desc: 'Download a direct file URL to the device Downloads folder.',
    params: { url: S('Direct https URL to the file.'), filename: S('Optional file name.', false) },
    risk: 'medium',
  },
  download_audio: {
    group: 'media',
    desc: 'Download the audio track of a song or video as an audio file. The server resolves the direct audio URL; if no resolver is configured this fails with a clear message rather than downloading a web page.',
    params: {
      query: S('Song title, artist, or a page URL (YouTube/SoundCloud).'),
      bitrate: E('Target quality.', ['128', '192', '320'], false),
    },
    risk: 'medium',
  },
  install_apk: {
    group: 'media',
    desc: 'Open the system installer for an APK already downloaded on the device. The user confirms the install.',
    params: { path: S('Path or file name of the .apk in Downloads.') },
    risk: 'high',
  },

  // ---------------------------------------------------------------- files
  list_files: {
    group: 'files',
    desc: 'List files in a folder of shared storage.',
    params: { dir: S('Folder path, e.g. "Download" or "DCIM/Camera". Default Download.', false) },
    risk: 'low',
    observe: true,
  },
  move_file: {
    group: 'files',
    desc: 'Move a file to another folder.',
    params: { from: S('Source path.'), to: S('Destination folder path.') },
    risk: 'medium',
  },
  copy_file: {
    group: 'files',
    desc: 'Copy a file to another folder.',
    params: { from: S('Source path.'), to: S('Destination folder path.') },
    risk: 'medium',
  },
  rename_file: {
    group: 'files',
    desc: 'Rename a file in place.',
    params: { path: S('Current path.'), new_name: S('New file name, with extension.') },
    risk: 'medium',
  },
  delete_file: {
    group: 'files',
    desc: 'Delete a file. Always requires explicit user confirmation.',
    params: { path: S('Path of the file to delete.') },
    risk: 'high',
  },
  create_folder: {
    group: 'files',
    desc: 'Create a folder in shared storage.',
    params: { path: S('Folder path to create.') },
    risk: 'low',
  },

  // ---------------------------------------------------------------- social
  instagram_post: {
    group: 'social',
    desc: 'Share a photo or video to Instagram as a story or a feed post. Uses the official Android share intent, then finishes the flow on screen.',
    params: {
      caption: S('Caption text.'),
      media_path: S('Path of the image/video to post. Omit to use the most recent item in the gallery.', false),
      as_story: B('true for a story, false/absent for a feed post.'),
    },
    risk: 'high',
  },
  instagram_dm: {
    group: 'social',
    desc: 'Send an Instagram direct message to a handle.',
    params: { handle: S('Instagram handle without @.'), message: S('Message text.') },
    risk: 'high',
  },
  x_search: {
    group: 'social',
    desc: 'Search X (Twitter) for a query and read the results.',
    params: { query: S('Search terms.') },
    risk: 'low',
  },
  x_post: {
    group: 'social',
    desc: 'Compose a post on X. The user presses Post.',
    params: { text: S('Post text, max 280 characters.') },
    risk: 'high',
  },

  // ---------------------------------------------------------------- assistant control
  ask_user: {
    group: 'assistant',
    desc: 'Ask the user a question and wait for the answer. Use when you need a value you cannot obtain (a password, an OTP, a choice between several contacts). Provide options when the answer is a choice.',
    params: {
      question: S('The question, in the user\'s language.'),
      options: S('Optional comma-separated choices. Leave empty for free text input.', false),
      secret: B('true when the answer is a password or OTP so the field is masked.'),
    },
    risk: 'low',
  },
  pause_for_user: {
    group: 'assistant',
    desc: 'Stop the plan here and hand control to the user, e.g. right before a payment. The plan resumes only when the user says so.',
    params: { reason: S('Why you are stopping, in the user\'s language.') },
    risk: 'low',
  },
  speak: {
    group: 'assistant',
    desc: 'Say something out loud without ending the task.',
    params: { text: S('What to say.') },
    risk: 'low',
  },
  notify: {
    group: 'assistant',
    desc: 'Post a notification the user can read later.',
    params: { title: S('Notification title.'), body: S('Notification body.') },
    risk: 'low',
  },
  finish: {
    group: 'assistant',
    desc: 'End the task and report the outcome to the user. Always the last step.',
    params: { summary: S('One or two sentences describing what actually happened, in the user\'s language.') },
    risk: 'low',
  },
};

/** Actions whose result must be fed back to the model before it continues. */
export const OBSERVING_ACTIONS = new Set(
  Object.entries(ACTIONS).filter(([, a]) => a.observe).map(([name]) => name),
);

/** Actions that always need a human confirmation, whatever the model says. */
export const ALWAYS_CONFIRM = new Set([
  'call', 'send_sms', 'send_whatsapp', 'whatsapp_call', 'send_email',
  'delete_file', 'install_apk', 'instagram_post', 'instagram_dm', 'x_post',
]);

export const ACTION_NAMES = Object.keys(ACTIONS);

/** Human-readable one-line catalogue used in the prompt. */
export function catalogue() {
  return ACTION_NAMES.map((name) => {
    const a = ACTIONS[name];
    const params = Object.entries(a.params)
      .map(([k, v]) => {
        const t = v.type === 'enum' ? v.values.join('|') : v.type;
        return `${k}:${t}${v.required ? '' : '?'}`;
      })
      .join(', ');
    return `- ${name}(${params}) — ${a.desc}`;
  }).join('\n');
}
