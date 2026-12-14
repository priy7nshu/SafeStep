/**
 * SafeStep in the browser — the same four screens as the Android app:
 * Home, SafeStep (camera), FootPilot (map) and Settings.
 *
 * Safety rule, kept from the phone app: never say or buzz "safe to cross".
 * The browser version does not judge traffic lights at all.
 */

import { applyTranslations, setLang, t, spoken, getLang } from './i18n.js';
import * as store from './store.js';
import { GlassesLink, SUPPORTED as BLE_SUPPORTED, friendlyBleError } from './ble.js';
import { buzz, codeFor } from './buzz.js';
import { Vision } from './vision.js';
import { Talker, Listener } from './voice.js';
import { FootPilot } from './map.js';

const $ = (id) => document.getElementById(id);

const els = {
  status: $('statusText'),
  pages: {
    home: $('pageHome'),
    safe: $('pageSafe'),
    foot: $('pageFoot'),
    settings: $('pageSettings'),
  },
  navButtons: Array.from(document.querySelectorAll('.nav-item')),
  masterToggle: $('masterToggle'),
  masterStateText: $('masterStateText'),
  homeStatus: $('homeStatus'),
  bleNote: $('bleNote'),
  connect: $('homeConnectButton'),
  mic: $('micButton'),
  listenToggle: $('listenToggleButton'),
  voiceStatus: $('voiceStatus'),
  heard: $('heardText'),
  voiceOff: $('voiceOffButton'),
  cameraBadge: $('cameraStatusBadge'),
  video: $('cameraPreview'),
  canvas: $('cameraOverlay'),
  cameraPlaceholder: $('cameraPlaceholder'),
  seenChips: $('seenChips'),
  cameraStatus: $('cameraStatus'),
  describe: $('describeButton'),
  liveAddress: $('liveAddressText'),
  mapFrame: $('mapFrame'),
  fullMap: $('mapFullButton'),
  destination: $('destinationText'),
  destButton: $('destButton'),
  startNav: $('startNavButton'),
  stopNav: $('stopNavButton'),
  whereAmI: $('whereAmIButton'),
  turnCard: $('turnCard'),
  turnText: $('turnText'),
  turnDistance: $('turnDistance'),
  searchForm: $('searchForm'),
  searchInput: $('searchInput'),
  mapHint: $('mapHint'),
  keyInput: $('settingsGeminiKey'),
  keyStatus: $('keyStatus'),
  saveKey: $('saveKeyButton'),
  testKey: $('testKeyButton'),
  removeKey: $('removeKeyButton'),
  languageSelect: $('settingsLanguage'),
  warnDistance: $('settingsWarnDistance'),
  powerOff: $('powerOffButton'),
  toast: $('toast'),
  dialog: $('confirmDialog'),
  confirmTitle: $('confirmTitle'),
  confirmBody: $('confirmBody'),
  confirmYes: $('confirmYes'),
  confirmNo: $('confirmNo'),
};

const talker = new Talker();
const glasses = new GlassesLink();
const vision = new Vision({
  video: els.video,
  canvas: els.canvas,
  onHazard: (detection) => onHazard(detection),
});

let footpilot = null;
let page = 'home';
let safetyOn = store.get('on');
let warningsMuted = false;

/* ------------------------------- helpers ------------------------------- */

let toastTimer = null;
function toast(message, ms = 3200) {
  els.toast.textContent = message;
  els.toast.classList.add('show');
  window.clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => els.toast.classList.remove('show'), ms);
}

function setStatus(text, tone = '') {
  els.status.textContent = text;
  els.status.classList.remove('ok', 'alert');
  if (tone) els.status.classList.add(tone);
}

function say(text, { force = true } = {}) {
  if (!text) return;
  if (!store.get('voice') && !force) return;
  talker.speak(text, { force });
}

function answer(text) {
  if (!store.get('speakAnswers')) return;
  say(text, { force: true });
  els.heard.textContent = text;
}

/** Two questions in a row, like the app's confirmThen. Both can be answered with the keyboard. */
function confirmTwice(title, first, second) {
  const ask = (heading, body) =>
    new Promise((resolve) => {
      els.confirmTitle.textContent = heading;
      els.confirmBody.textContent = body;
      els.dialog.showModal();

      const done = (value) => {
        els.confirmYes.removeEventListener('click', yes);
        els.confirmNo.removeEventListener('click', no);
        els.dialog.close();
        resolve(value);
      };
      const yes = () => done(true);
      const no = () => done(false);
      els.confirmYes.addEventListener('click', yes);
      els.confirmNo.addEventListener('click', no);
    });

  return (async () => (await ask(title, first)) && (await ask('Are you sure?', second)))();
}

/* ------------------------------- pages -------------------------------- */

function showPage(name) {
  if (!els.pages[name]) name = 'home';
  page = name;
  if (window.location.hash !== `#${name}`) {
    history.replaceState(null, '', `#${name}`);
  }
  Object.entries(els.pages).forEach(([key, node]) => {
    const active = key === name;
    node.classList.toggle('is-active', active);
    node.hidden = !active;
  });

  els.navButtons.forEach((button) => {
    const active = button.dataset.page === name;
    button.classList.toggle('is-active', active);
    if (active) button.setAttribute('aria-current', 'page');
    else button.removeAttribute('aria-current');
  });

  if (name === 'foot') {
    if (!footpilot) {
      footpilot = createFootPilot();
      footpilot.init();
      footpilot.setRotate(store.get('rotateMap'));
    } else {
      window.setTimeout(() => footpilot.map.invalidateSize(), 60);
    }
  }
  if (name !== 'settings' && page === 'settings') {
    /* nothing to stop: settings only changes values as you touch them */
  }
  window.scrollTo({ top: 0, behavior: 'smooth' });
}

els.navButtons.forEach((button) => {
  button.addEventListener('click', () => showPage(button.dataset.page));
});
window.addEventListener('hashchange', () => {
  const name = window.location.hash.replace('#', '') || 'home';
  if (name !== page) showPage(name);
});
$('homeOpenCamera').addEventListener('click', () => showPage('safe'));
$('homeOpenMap').addEventListener('click', () => showPage('foot'));

/* ------------------------------- master ------------------------------- */

function renderMaster() {
  els.masterToggle.setAttribute('aria-checked', String(safetyOn));
  els.masterToggle.setAttribute('aria-label', safetyOn ? 'SafeStep warnings on' : 'SafeStep warnings off');
  els.masterStateText.textContent = safetyOn ? 'On — watching and buzzing' : 'Off — quiet';
  els.cameraBadge.textContent = safetyOn ? '📷  Camera is on' : '📷  Camera is off';
}

async function setSafety(on) {
  safetyOn = on;
  store.set('on', on);
  renderMaster();
  if (on) {
    if (store.get('camera')) await startCamera();
    setStatus('Watching. The camera and the glasses are with you.', 'ok');
  } else {
    stopCamera();
    setStatus('SafeStep is off. Warnings are silent.');
  }
  answer(on ? 'SafeStep on.' : 'SafeStep off.');
}

els.masterToggle.addEventListener('click', () => setSafety(!safetyOn));

/* ------------------------------- glasses ------------------------------ */

function renderGlasses(name) {
  const connected = Boolean(name);
  els.homeStatus.textContent = connected ? `Connected to ${name}` : 'Not connected yet';
  els.bleNote.classList.add('hidden');
  if (connected) {
    setStatus(`Glasses: ${name} connected.`, 'ok');
    if (store.get('speakGlasses')) answer('Glasses connected.');
  } else {
    setStatus(t('statusIdle'));
  }
}

els.connect.addEventListener('click', async () => {
  if (!BLE_SUPPORTED) {
    els.bleNote.textContent = 'This browser has no Web Bluetooth. Use Chrome or Edge. Everything else on this page still works.';
    els.bleNote.classList.remove('hidden');
    setStatus('Bluetooth is not available in this browser.', 'alert');
    return;
  }

  els.connect.disabled = true;
  els.connect.textContent = 'LOOKING…';
  try {
    const name = await glasses.connect();
    renderGlasses(name);
    await glasses.ping().catch(() => {});
  } catch (error) {
    els.bleNote.textContent = friendlyBleError(error);
    els.bleNote.classList.remove('hidden');
    setStatus('The glasses are not connected.', 'alert');
  } finally {
    els.connect.disabled = false;
    els.connect.textContent = t('connectGlasses');
  }
});

glasses.addEventListener('disconnected', () => {
  renderGlasses(null);
  setStatus('The glasses went away. Tap CONNECT GLASSES again.', 'alert');
  if (store.get('speakGlasses')) answer('Glasses disconnected.');
});

function signal(code) {
  if (!safetyOn) return Promise.resolve(false);
  return buzz(code, {
    glasses: store.get('glassesBuzz') ? glasses : null,
    vibrate: store.get('vibrate'),
  });
}

/* -------------------------------- camera ------------------------------ */

async function startCamera() {
  try {
    await vision.start();
    els.cameraPlaceholder.classList.add('hidden');
    els.cameraStatus.textContent = vision.detecting
      ? 'Camera is on. Finding what is in front of you on this device.'
      : 'Camera is on. The on-device model did not load, so boxes stay empty.';
    els.cameraBadge.textContent = '📷  Camera is on';
    setStatus('Camera on.');
  } catch (error) {
    els.cameraPlaceholder.classList.remove('hidden');
    els.cameraStatus.textContent = 'The camera could not start. Allow the camera, then try again.';
    toast(String(error?.message || error));
    setStatus('The camera is blocked.', 'alert');
  }
}

function stopCamera() {
  vision.stop();
  els.cameraPlaceholder.classList.remove('hidden');
  els.seenChips.classList.add('hidden');
  els.cameraStatus.textContent = 'Camera is off.';
}

let lastAlert = 0;
function onHazard(detection) {
  if (!safetyOn) return;
  const isVehicle = detection.label === 'vehicle';
  const code = codeFor(detection.label) || 'O';
  const threshold = Number(store.get('warnDistance'));

  if (detection.distance <= threshold) {
    signal(code);
    const now = Date.now();
    if (now - lastAlert > 2500) {
      lastAlert = now;
      const word = isVehicle ? spoken('car') : spoken('obstacle');
      const speakCar = store.get('speakCar');
      const speakObstacle = store.get('speakObstacle');
      if ((isVehicle && speakCar) || (!isVehicle && speakObstacle)) say(`${word}. ${detection.distance.toFixed(0)} metres.`);
    }
  }

  els.seenChips.textContent = `${detection.rawLabel} · ${detection.distance.toFixed(1)} m`;
  els.seenChips.classList.remove('hidden');
}

els.describe.addEventListener('click', async () => {
  if (!vision.isRunning) {
    answer('The camera is off. Show me the road first: Settings, camera on.');
    return;
  }
  const text = vision.describe();
  answer(text);
  if (text.startsWith('Nothing')) signal('C');
});

els.voiceOff.addEventListener('click', () => {
  warningsMuted = true;
  talker.cancel();
  listener.stop();
  setStatus('Voice is off. Alarms stay quiet until you tap a button again.');
  toast('Voice off. Tap CONNECT GLASSES or a control to get answers again.');
});
els.voiceOff.addEventListener('focus', () => {
  warningsMuted = false;
});

/* -------------------------------- voice ------------------------------- */

const listener = new Listener({
  onText: (text) => handleHeard(text),
  onState: (state) => {
    if (state === 'listening') els.mic.textContent = '●  LISTENING…';
    else els.mic.textContent = t('tapSpeak');
  },
  onError: (message) => {
    els.voiceStatus.textContent = message;
    answer(message);
  },
});

els.mic.addEventListener('click', () => {
  warningsMuted = false;
  answer(spoken('listening'));
  listener.listenOnce();
});

els.listenToggle.addEventListener('click', () => {
  if (listener.listening) {
    listener.stop();
    els.voiceStatus.textContent = 'Listening is off. Tap the microphone when you are ready.';
    answer('Listening off.');
  } else {
    listener.listenAlways();
    els.voiceStatus.textContent = 'Listening. Say “help” for the whole list.';
    answer('Listening. Ask “where am I”?');
  }
});

const COMMANDS = [
  { match: /(where am i|where i am|मैं कहाँ|আমি কোথায়)/i, run: () => whereAmI() },
  { match: /(what.*front|front of me|सामने|সামনে)/i, run: () => els.describe.click() },
  { match: /(where should i go|where to go|कहाँ जाना|কোথায় যাব)/i, run: () => nextTurn() },
  { match: /(start walking|start nav|चलना शुरू|হাঁটা শুরু)/i, run: () => startWalking() },
  { match: /(stop walking|stop nav|रोकें|থামুন|stop$)/i, run: () => stopWalking() },
  { match: /(take me to|go to|navigate to|ले चलो|নিয়ে চলো)/i, run: (text) => takeMeTo(text) },
  { match: /(camera on|start camera|कैमरा चालू|ক্যামেরা চালু)/i, run: () => toggleCamera(true) },
  { match: /(camera off|stop camera|कैमरा बंद|ক্যামেরা বন্ধ)/i, run: () => toggleCamera(false) },
  { match: /(flashlight|torch)/i, run: () => answer('The browser has no torch control. Use the phone’s own torch.') },
  { match: /(battery|बैटरी|ব্যাটারি)/i, run: () => battery() },
  { match: /(safe ?step off|turn off|बंद करो|বন্ধ করো)/i, run: () => turnOff() },
  { match: /(safe ?step on|turn on|चालू करो|চালু করো)/i, run: () => setSafety(true) },
  { match: /(connect.*glass|glasses|चश्मा|চশমা)/i, run: () => els.connect.click() },
  { match: /(help|मदद|সাহায্য)/i, run: () => help() },
];

function handleHeard(text) {
  els.heard.textContent = `Heard: “${text}”`;
  const command = COMMANDS.find((entry) => entry.match.test(text));
  if (command) {
    command.run(text);
    return;
  }
  askBrain(text);
}

function help() {
  const list = t('voiceHints');
  els.voiceStatus.textContent = list;
  answer(list);
}

/* -------------------------------- brain ------------------------------- */

async function askBrain(text) {
  const key = store.get('geminiKey');
  try {
    const payload = key
      ? await askGeminiDirect(text, key)
      : await askServer(text);
    if (!payload) {
      answer(spoken('notFound'));
      return;
    }
    if (payload.action) {
      const command = COMMANDS.find((entry) => entry.match.test(payload.action));
      command?.run(payload.action);
    }
    if (payload.reply) answer(payload.reply);
  } catch {
    answer(spoken('notFound'));
  }
}

async function askGeminiDirect(prompt, key) {
  const model = 'gemini-2.0-flash';
  const response = await fetch(
    `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(key)}`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        contents: [
          {
            role: 'user',
            parts: [
              {
                text:
                  'You are the SafeStep assistant for a blind walker. Answer in one short sentence. ' +
                  'Never claim a traffic light colour and never say it is safe to cross. ' +
                  `Command: ${prompt}`,
              },
            ],
          },
        ],
        generationConfig: { temperature: 0.2, maxOutputTokens: 80 },
      }),
    }
  );
  if (!response.ok) throw new Error('Gemini refused the key.');
  const data = await response.json();
  const text = data?.candidates?.[0]?.content?.parts?.map((part) => part.text).join('') || '';
  return text ? { reply: text.trim(), action: '' } : null;
}

async function askServer(prompt) {
  const response = await fetch('/api/assistant', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ prompt, lang: getLang() }),
  });
  if (!response.ok) return null;
  return response.json();
}

/* ------------------------------- footpilot ---------------------------- */

function createFootPilot() {
  const pilot = new FootPilot({
    mapEl: $('map'),
    onSay: (text) => {
      if (store.get('readTurns')) say(text, { force: true });
    },
    onBuzz: (code) => {
      if (store.get('buzzTurns')) signal(code);
    },
    onAddress: (text) => {
      els.liveAddress.textContent = text;
    },
  });

  pilot.addEventListener('position', () => {
    els.liveAddress.textContent = `📍  ${pilot.accuracy ? `Accurate to about ${Math.round(pilot.accuracy)} m.` : 'Location found.'}`;
  });

  pilot.addEventListener('location-denied', () => {
    els.liveAddress.textContent = '📍  Location is blocked. Allow it to use FootPilot.';
    setStatus('Location is blocked in this browser.', 'alert');
  });

  pilot.addEventListener('destination', (event) => {
    const detail = event.detail;
    els.destination.textContent = detail.name;
    els.mapHint.textContent = `Chosen: ${detail.name}`;
    answer(`${detail.name} chosen. Tap START WALKING.`);
  });

  pilot.addEventListener('route', (event) => {
    const route = event.detail;
    if (!route) return;
    els.mapHint.textContent = `${route.direct ? 'Straight line' : 'Walking route'} · ${(route.distance / 1000).toFixed(2)} km`;
  });

  pilot.addEventListener('progress', (event) => {
    const { remaining, turn, nextDistance } = event.detail;
    els.turnCard.classList.remove('hidden');
    els.turnText.textContent = turn === 'straight' ? 'Straight ahead' : `Turn ${turn}`;
    els.turnDistance.textContent = `${Math.round(nextDistance)} m to the turn · ${(remaining / 1000).toFixed(2)} km left`;
  });

  return pilot;
}

function ensureFoot() {
  if (!footpilot) {
    footpilot = createFootPilot();
    footpilot.init();
    footpilot.setRotate(store.get('rotateMap'));
  }
  return footpilot;
}

async function takeMeTo(text) {
  const query = text.replace(/^.*?(take me to|go to|navigate to|ले चलो|নিয়ে চলো)\s*/i, '').trim();
  const place = query || text;
  showPage('foot');
  const pilot = ensureFoot();
  els.mapHint.textContent = `Looking for “${place}”…`;
  const found = await pilot.findPlace(place, getLang());
  if (!found) {
    els.mapHint.textContent = `No place called “${place}”. Try another name.`;
    answer(`I could not find ${place}.`);
  }
}

async function whereAmI() {
  showPage('foot');
  const pilot = ensureFoot();
  if (!pilot.position) {
    answer('I am still finding your location. Tap once you see the map.');
    return;
  }
  try {
    const place = await pilot.whereAmI();
    els.liveAddress.textContent = `📍  ${place.name}`;
    answer(`${place.name}. Accurate to about ${place.accuracy} metres.`);
  } catch {
    answer('I found your location but not its name.');
  }
}

function nextTurn() {
  if (footpilot?.navigating) {
    footpilot._step();
    return;
  }
  if (els.destination.textContent === 'Nothing chosen yet') {
    answer('Nothing chosen yet. Say “take me to the market”.');
  } else {
    answer('Tap START WALKING, then I will call each turn.');
  }
}

async function startWalking() {
  showPage('foot');
  const pilot = ensureFoot();
  if (!pilot.destination) {
    answer('Choose a place first. Tap the map, or say “take me to the market”.');
    return;
  }
  if (!pilot.position) {
    answer('I am still finding your location.');
    return;
  }
  if (!pilot.route) await pilot.routeToDestination();
  pilot.start();
  signal('N');
  answer('Walking started. I will call each turn.');
}

function stopWalking() {
  if (!footpilot) return;
  footpilot.stop();
  signal('S');
  answer('Walking stopped.');
}

async function toggleCamera(on) {
  store.set('camera', on);
  const box = $('swCamera');
  if (box) box.checked = on;
  if (on) {
    showPage('safe');
    await startCamera();
  } else {
    stopCamera();
    answer('Camera off.');
  }
}

function battery() {
  if (!navigator.getBattery) {
    answer('This browser does not share the battery level.');
    return;
  }
  navigator.getBattery().then((info) => {
    answer(`Battery ${Math.round(info.level * 100)} percent.`);
  });
}

async function turnOff() {
  const yes = await confirmTwice('Turn off SafeStep?', 'Warnings, the camera and the microphone stop.', 'This silences every alarm. Turn it back on with the switch.');
  if (!yes) {
    answer('SafeStep is still on.');
    return;
  }
  await setSafety(false);
}

els.destButton.addEventListener('click', () => {
  answer('Say where you want to go.');
  listener.listenOnce();
});
els.startNav.addEventListener('click', () => startWalking());
els.stopNav.addEventListener('click', () => stopWalking());
els.whereAmI.addEventListener('click', () => whereAmI());
els.searchForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const query = els.searchInput.value.trim();
  if (!query) return;
  const pilot = ensureFoot();
  els.mapHint.textContent = `Looking for “${query}”…`;
  const found = await pilot.findPlace(query, getLang());
  if (!found) els.mapHint.textContent = `No place called “${query}”. Try another name.`;
});

els.fullMap.addEventListener('click', () => {
  els.mapFrame.classList.toggle('fullscreen');
  const open = els.mapFrame.classList.contains('fullscreen');
  els.fullMap.textContent = open ? '⛶  BACK TO THE APP' : t('fullMap');
  window.setTimeout(() => footpilot?.map.invalidateSize(), 80);
});

/* ------------------------------- settings ----------------------------- */

function bindSwitch(id, key, onChange) {
  const box = $(id);
  box.checked = Boolean(store.get(key));
  box.addEventListener('change', () => {
    store.set(key, box.checked);
    onChange?.(box.checked);
  });
}

bindSwitch('swSpeak', 'voice', (on) => {
  talker.enabled = on;
  if (on) answer('Speaking on.');
});
bindSwitch('swVibrate', 'vibrate');
bindSwitch('swGlasses', 'glassesBuzz');
bindSwitch('swDetect', 'detect');
bindSwitch('swSpeakCar', 'speakCar');
bindSwitch('swSpeakObstacle', 'speakObstacle');
bindSwitch('swSpeakGlasses', 'speakGlasses');
bindSwitch('swSpeakTurns', 'speakTurns');
bindSwitch('swSpeakAnswers', 'speakAnswers');
bindSwitch('swReadTurns', 'readTurns');
bindSwitch('swBuzzTurns', 'buzzTurns');
bindSwitch('swRotateMap', 'rotateMap', (on) => footpilot?.setRotate(on));

$('swCamera').checked = Boolean(store.get('camera'));
$('swCamera').addEventListener('change', (event) => toggleCamera(event.target.checked));

els.warnDistance.value = String(store.get('warnDistance'));
els.warnDistance.addEventListener('change', () => {
  store.set('warnDistance', Number(els.warnDistance.value));
});

els.languageSelect.value = store.get('lang');
els.languageSelect.addEventListener('change', () => setLanguage(els.languageSelect.value));

document.querySelectorAll('.lang').forEach((button) => {
  button.addEventListener('click', () => setLanguage(button.dataset.lang));
});

function setLanguage(lang) {
  store.set('lang', lang);
  setLang(lang);
  applyTranslations();
  els.languageSelect.value = lang;
  document.querySelectorAll('.lang').forEach((button) => {
    const active = button.dataset.lang === lang;
    button.classList.toggle('is-on', active);
    button.setAttribute('aria-pressed', String(active));
  });
  els.connect.textContent = t('connectGlasses');
  els.mic.textContent = t('tapSpeak');
  if (footpilot) footpilot._lastTurnKey = '';
  answer({ en: 'English.', hi: 'हिन्दी।', bn: 'বাংলা।' }[lang] || 'English.');
}

els.saveKey.addEventListener('click', () => {
  const value = els.keyInput.value.trim();
  if (!value) {
    els.keyStatus.textContent = 'Paste a key first.';
    els.keyStatus.classList.add('warn');
    return;
  }
  store.set('geminiKey', value);
  els.keyStatus.classList.remove('warn');
  els.keyStatus.textContent = 'Key saved on this device only.';
  answer('Key saved.');
});

els.removeKey.addEventListener('click', () => {
  store.set('geminiKey', '');
  els.keyInput.value = '';
  els.keyStatus.classList.remove('warn');
  els.keyStatus.textContent = 'Key removed. Commands still work without AI.';
  answer('Key removed.');
});

els.testKey.addEventListener('click', async () => {
  const key = els.keyInput.value.trim() || store.get('geminiKey');
  els.keyStatus.classList.remove('warn');
  if (!key) {
    els.keyStatus.textContent = 'No key to test. Paste one first.';
    els.keyStatus.classList.add('warn');
    return;
  }
  els.keyStatus.textContent = 'Testing…';
  try {
    const answerText = await askGeminiDirect('Say the word ready.', key);
    els.keyStatus.textContent = `The key works. Gemini said: ${answerText?.reply || 'ready'}`;
  } catch {
    els.keyStatus.textContent = 'The key did not work. Check it in Google AI Studio.';
    els.keyStatus.classList.add('warn');
  }
});

$('keyStatus').textContent = store.get('geminiKey') ? 'A key is saved on this device.' : 'No key saved. Word-for-word commands still work.';
els.keyInput.value = store.get('geminiKey') || '';

document.querySelectorAll('[data-jump]').forEach((button) => {
  button.addEventListener('click', () => {
    const target = $(button.dataset.jump);
    target?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    target?.setAttribute('tabindex', '-1');
    target?.focus({ preventScroll: true });
  });
});

els.powerOff.addEventListener('click', () => turnOff());

/* -------------------------------- start ------------------------------- */

function boot() {
  setLang(store.get('lang'));
  applyTranslations();

  talker.enabled = Boolean(store.get('voice'));
  safetyOn = Boolean(store.get('on'));
  renderMaster();
  renderGlasses(null);
  setStatus(t('statusIdle'));

  if (store.get('camera') && safetyOn) startCamera();

  if (!BLE_SUPPORTED) {
    els.bleNote.textContent = 'This browser has no Web Bluetooth. Everything except the glasses still works. Use Chrome or Edge for the glasses.';
    els.bleNote.classList.remove('hidden');
  }

  document.querySelectorAll('.lang').forEach((button) => {
    const active = button.dataset.lang === store.get('lang');
    button.classList.toggle('is-on', active);
    button.setAttribute('aria-pressed', String(active));
  });

  els.languageSelect.value = store.get('lang');
  els.warnDistance.value = String(store.get('warnDistance'));

  // A first tap unlocks speech in iOS Safari and satisfies autoplay rules.
  const unlock = () => {
    talker.speak(' ', { force: false });
    document.removeEventListener('pointerdown', unlock);
    document.removeEventListener('keydown', unlock);
  };
  document.addEventListener('pointerdown', unlock, { once: true });
  document.addEventListener('keydown', unlock, { once: true });
}

showPage(window.location.hash.replace('#', '') || 'home');
boot();

// Exposed for debugging in the console; not part of the UI.
window.safestep = { store, glasses, vision, get footpilot() { return footpilot; }, talker, listener };
