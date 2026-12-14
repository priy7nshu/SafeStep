/**
 * Small settings store. It keeps the same names as the Android Prefs so the two
 * apps are easy to compare. Nothing leaves this device except the Gemini key,
 * which is only sent to Google when the user asks for an AI answer.
 */

const KEY = 'safestep.web.v1';

export const DEFAULTS = {
  lang: 'en',
  on: true,
  voice: true,
  vibrate: true,
  glassesBuzz: true,
  camera: false,
  detect: true,
  warnDistance: 2,
  speakCar: true,
  speakObstacle: true,
  speakGlasses: true,
  speakTurns: true,
  speakAnswers: true,
  readTurns: true,
  buzzTurns: true,
  rotateMap: true,
  geminiKey: '',
  aiUsed: false,
};

function read() {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

let cache = { ...DEFAULTS, ...read() };

export function get(key) {
  return cache[key];
}

export function all() {
  return { ...cache };
}

export function set(key, value) {
  cache = { ...cache, [key]: value };
  try {
    localStorage.setItem(KEY, JSON.stringify(cache));
  } catch {
    /* Private mode: keep the value in memory only. */
  }
  return value;
}

export function reset() {
  cache = { ...DEFAULTS };
  try {
    localStorage.removeItem(KEY);
  } catch {
    /* ignore */
  }
}
