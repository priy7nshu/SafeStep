/**
 * The three languages the Android app ships: English, Hindi and Bangla.
 * One choice changes the screen, the spoken voice and the microphone language.
 */

export const LANGS = {
  en: { label: 'English', tag: 'en-IN', speech: 'en-IN' },
  hi: { label: 'हिन्दी', tag: 'hi-IN', speech: 'hi-IN' },
  bn: { label: 'বাংলা', tag: 'bn-IN', speech: 'bn-IN' },
};

export const STRINGS = {
  en: {
    brandSub: 'FootPilot inside',
    voiceOff: 'VOICE OFF',
    statusIdle: 'Glasses not connected. Tap CONNECT GLASSES.',
    yourGlasses: 'YOUR GLASSES',
    glassesHint: 'Switch the glasses on. Both motors buzz once.',
    connectGlasses: 'CONNECT GLASSES',
    sayCommand: 'SAY A COMMAND',
    tapSpeak: '🎤\u00a0 TAP, THEN SPEAK',
    stopListening: '⏸\u00a0 STOP LISTENING',
    voiceHints:
      'Where am I · what is in front of me · where should I go · start walking · take me to the market · camera on · flashlight on · battery · safe step off · help',
    language: 'LANGUAGE',
    cameraView: 'Camera view',
    walkSomewhere: 'Walk somewhere',
    safetyNote:
      'SafeStep is an experimental assistance device. It supports, but never replaces, a white cane, a guide dog, or your own care at a crossing.',
    safeSub: 'What the camera sees right now. Its switches are in Settings.',
    cameraPaused: 'Camera is paused.<br />Turn it on in Settings.',
    cameraOff: 'Camera is off.',
    describe: '🔊\u00a0 What is in front of me?',
    lightTitle: 'TRAFFIC LIGHTS',
    lightNote:
      'The browser version does not read traffic-light colours. It never says “green light, cross” on its own. Keep using a cane and your own care at a crossing.',
    footSub: 'Search a place or tap the map, then walk. Turns buzz on your glasses. No key, no account.',
    fullMap: '⛶\u00a0 FULL SCREEN MAP',
    whereTo: 'WHERE TO?',
    sayInstead: '🎤\u00a0 Say it instead',
    startWalking: 'START WALKING',
    stop: 'Stop',
    nextTurn: 'NEXT TURN',
    whereAmI: 'Where am I?',
    settingsSub: 'Every switch in the browser app, in one place.',
  },
  hi: {
    brandSub: 'FootPilot अंदर है',
    voiceOff: 'आवाज़ बंद',
    statusIdle: 'चश्मा जुड़ा नहीं है। CONNECT GLASSES दबाएँ।',
    yourGlasses: 'आपका चश्मा',
    glassesHint: 'चश्मा चालू करें। दोनों मोटर एक बार कंपन करेंगे।',
    connectGlasses: 'चश्मा जोड़ें',
    sayCommand: 'आदेश बोलें',
    tapSpeak: '🎤\u00a0 दबाएँ, फिर बोलें',
    stopListening: '⏸\u00a0 सुनना बंद करें',
    voiceHints: 'मैं कहाँ हूँ · सामने क्या है · कहाँ जाना है · चलना शुरू करो · मुझे बाज़ार ले चलो · कैमरा चालू · बैटरी · मदद',
    language: 'भाषा',
    cameraView: 'कैमरा देखें',
    walkSomewhere: 'कहीं चलें',
    safetyNote: 'SafeStep एक प्रयोगात्मक सहायक है। यह छड़ी, गाइड डॉग या सड़क पार करते समय आपकी अपनी सावधानी की जगह नहीं ले सकता।',
    safeSub: 'कैमरा अभी क्या देख रहा है। इसके स्विच सेटिंग्स में हैं।',
    cameraPaused: 'कैमरा रुका है।<br />सेटिंग्स में चालू करें।',
    cameraOff: 'कैमरा बंद है।',
    describe: '🔊\u00a0 सामने क्या है?',
    lightTitle: 'ट्रैफ़िक लाइट',
    lightNote: 'ब्राउज़र संस्करण ट्रैफ़िक लाइट का रंग नहीं पढ़ता। यह अपने आप “हरी बत्ती, पार करें” नहीं कहता। छड़ी और अपनी सावधानी साथ रखें।',
    footSub: 'जगह खोजें या नक्शे पर दबाएँ, फिर चलें। मोड़ चश्मे में कंपन करेंगे। कोई कुंजी नहीं, कोई खाता नहीं।',
    fullMap: '⛶\u00a0 पूरा नक्शा',
    whereTo: 'कहाँ जाना है?',
    sayInstead: '🎤\u00a0 बोलकर बताएँ',
    startWalking: 'चलना शुरू करें',
    stop: 'रोकें',
    nextTurn: 'अगला मोड़',
    whereAmI: 'मैं कहाँ हूँ?',
    settingsSub: 'ब्राउज़र ऐप की सारी सेटिंग्स एक जगह।',
  },
  bn: {
    brandSub: 'FootPilot ভেতরে',
    voiceOff: 'আওয়াজ বন্ধ',
    statusIdle: 'চশমা যুক্ত নয়। CONNECT GLASSES চাপুন।',
    yourGlasses: 'আপনার চশমা',
    glassesHint: 'চশমা চালু করুন। দুটি মোটর একবার কাঁপবে।',
    connectGlasses: 'চশমা যুক্ত করুন',
    sayCommand: 'একটি নির্দেশ বলুন',
    tapSpeak: '🎤\u00a0 চাপুন, তারপর বলুন',
    stopListening: '⏸\u00a0 শোনা বন্ধ করুন',
    voiceHints: 'আমি কোথায় · সামনে কী আছে · কোথায় যাব · হাঁটা শুরু করো · আমাকে বাজার নিয়ে চলো · ক্যামেরা চালু · ব্যাটারি · সাহায্য',
    language: 'ভাষা',
    cameraView: 'ক্যামেরা দেখুন',
    walkSomewhere: 'কোথাও হাঁটুন',
    safetyNote: 'SafeStep একটি পরীক্ষামূলক সহায়ক। এটি লাঠি, গাইড কুকুর বা রাস্তা পার হওয়ার সময় আপনার নিজের সতর্কতার বিকল্প নয়।',
    safeSub: 'ক্যামেরা এখন কী দেখছে। এর সুইচ সেটিংসে আছে।',
    cameraPaused: 'ক্যামেরা থেমে আছে।<br />সেটিংসে চালু করুন।',
    cameraOff: 'ক্যামেরা বন্ধ।',
    describe: '🔊\u00a0 সামনে কী আছে?',
    lightTitle: 'ট্রাফিক লাইট',
    lightNote: 'ব্রাউজার সংস্করণ ট্রাফিক লাইটের রং পড়ে না। এটি নিজে থেকে “সবুজ আলো, পার হোন” বলে না। লাঠি ও নিজের সতর্কতা সঙ্গে রাখুন।',
    footSub: 'জায়গা খুঁজুন বা ম্যাপে চাপুন, তারপর হাঁটুন। মোড়ে চশমা কাঁপবে। কোনো কী নেই, কোনো অ্যাকাউন্ট নেই।',
    fullMap: '⛶\u00a0 পুরো ম্যাপ',
    whereTo: 'কোথায় যাবেন?',
    sayInstead: '🎤\u00a0 বলে জানান',
    startWalking: 'হাঁটা শুরু করুন',
    stop: 'থামুন',
    nextTurn: 'পরের মোড়',
    whereAmI: 'আমি কোথায়?',
    settingsSub: 'ব্রাউজার অ্যাপের সব সেটিংস এক জায়গায়।',
  },
};

let current = 'en';

export function setLang(lang) {
  current = STRINGS[lang] ? lang : 'en';
  return current;
}

export function getLang() {
  return current;
}

export function speechTag() {
  return LANGS[current].speech;
}

export function t(key, fallback) {
  return STRINGS[current][key] ?? STRINGS.en[key] ?? fallback ?? key;
}

/** Replace the text of every element that carries data-i18n. */
export function applyTranslations(root = document) {
  root.querySelectorAll('[data-i18n]').forEach((node) => {
    const key = node.getAttribute('data-i18n');
    const value = STRINGS[current][key];
    if (!value) return;
    if (value.includes('<br')) node.innerHTML = value;
    else node.textContent = value;
  });
  document.documentElement.lang = current;
}

/** The four spoken categories of the Android app, plus its short phrases. */
export const SPOKEN = {
  en: { car: 'Car', obstacle: 'Obstacle', listening: 'Listening', notFound: 'I did not catch that.' },
  hi: { car: 'गाड़ी', obstacle: 'रुकावट', listening: 'सुन रहा हूँ', notFound: 'मैं समझ नहीं पाया।' },
  bn: { car: 'গাড়ি', obstacle: 'বাধা', listening: 'শুনছি', notFound: 'আমি বুঝতে পারিনি।' },
};

export function spoken(key) {
  return SPOKEN[current]?.[key] ?? SPOKEN.en[key] ?? key;
}
