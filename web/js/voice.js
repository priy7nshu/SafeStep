/**
 * Speech out and speech in, with the same rules as the Android app:
 * the microphone pauses while the app speaks, so it never answers itself.
 */

import { speechTag } from './i18n.js';

export class Talker {
  constructor() {
    this.synth = window.speechSynthesis || null;
    this.enabled = true;
    this.voice = null;
    this._pending = 0;
    this._pickVoice();
    if (this.synth) this.synth.addEventListener?.('voiceschanged', () => this._pickVoice());
  }

  _pickVoice() {
    if (!this.synth) return;
    const tag = speechTag();
    const voices = this.synth.getVoices();
    this.voice =
      voices.find((voice) => voice.lang === tag) ||
      voices.find((voice) => voice.lang?.startsWith(tag.slice(0, 2))) ||
      voices.find((voice) => voice.lang?.startsWith('en')) ||
      null;
  }

  /** Force is for answers to a tap or a command: they speak even when warnings are off. */
  speak(text, { force = false } = {}) {
    if (!this.synth || !text) return;
    if (!force && !this.enabled) return;
    this._pickVoice();
    this.synth.cancel();
    const utterance = new SpeechSynthesisUtterance(text);
    if (this.voice) utterance.voice = this.voice;
    utterance.lang = speechTag();
    utterance.rate = 0.98;
    utterance.pitch = 1;
    this._pending += 1;
    utterance.onend = () => {
      this._pending = Math.max(0, this._pending - 1);
    };
    this.synth.speak(utterance);
  }

  cancel() {
    this.synth?.cancel();
    this._pending = 0;
  }
}

export class Listener {
  constructor({ onText, onState, onError }) {
    const Recognition = window.SpeechRecognition || window.webkitSpeechRecognition;
    this.supported = Boolean(Recognition);
    this.Recognition = Recognition;
    this.onText = onText;
    this.onState = onState;
    this.onError = onError;
    this.recognition = null;
    this.listening = false;
    this._wantOn = false;
    this._startedAt = 0;
  }

  start() {
    if (!this.supported) {
      this.onError?.('This browser cannot listen. Chrome and Edge can.');
      return false;
    }
    if (this.listening) return true;

    const recognition = new this.Recognition();
    recognition.lang = speechTag();
    recognition.interimResults = false;
    recognition.continuous = false;
    recognition.maxAlternatives = 1;

    recognition.onresult = (event) => {
      const text = event.results?.[0]?.[0]?.transcript?.trim() || '';
      if (text) this.onText?.(text);
    };

    recognition.onstart = () => {
      this.listening = true;
      this._startedAt = Date.now();
      this.onState?.('listening');
    };

    recognition.onerror = (event) => {
      if (event.error === 'no-speech' || event.error === 'aborted') return;
      if (event.error === 'not-allowed' || event.error === 'service-not-allowed') {
        this._wantOn = false;
        this.onError?.('The microphone is blocked. Allow it in the browser, then try again.');
        return;
      }
      this.onError?.('I did not catch that.');
    };

    recognition.onend = () => {
      this.listening = false;
      this.onState?.('idle');
      // Keep listening only while the user wants it and the last try was short,
      // so a forgotten microphone closes itself instead of recording an hour.
      if (this._wantOn && Date.now() - this._startedAt < 12000) {
        window.setTimeout(() => {
          if (this._wantOn && !this.listening) this.start();
        }, 350);
      } else {
        this._wantOn = false;
      }
    };

    try {
      recognition.start();
      this.recognition = recognition;
      this._wantOn = true;
      return true;
    } catch (error) {
      this.onError?.(String(error?.message || error));
      return false;
    }
  }

  /** One deliberate press: listen for a single phrase. */
  listenOnce() {
    this._wantOn = false;
    if (this.listening) this.stop();
    window.setTimeout(() => {
      this._wantOn = false;
      this.start();
    }, 120);
    return true;
  }

  /** Continuous listening, like the app's hands-free mode. */
  listenAlways() {
    this._wantOn = true;
    if (!this.listening) this.start();
    return true;
  }

  stop() {
    this._wantOn = false;
    this.listening = false;
    try {
      this.recognition?.stop();
    } catch {
      /* ignore */
    }
    this.recognition = null;
    this.onState?.('idle');
  }
}
