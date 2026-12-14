/**
 * The glasses link, over Web Bluetooth.
 *
 * The Android app talks to the ESP32 over the Nordic UART Service and writes
 * plain lines: CMD:<code>:<seq>:<ttl_ms>\n. This file speaks the same protocol,
 * so the same hand-wired glasses work from a browser tab (Chrome, Edge, or
 * Android Chrome — Safari and Firefox have no Web Bluetooth).
 */

const SERVICE = '6e400001-b5a3-f393-e0a9-e50e24dcca9e';
const RX = '6e400002-b5a3-f393-e0a9-e50e24dcca9e';
const TX = '6e400003-b5a3-f393-e0a9-e50e24dcca9e';

export const SUPPORTED = typeof navigator !== 'undefined' && 'bluetooth' in navigator;

export class GlassesLink extends EventTarget {
  constructor() {
    super();
    this.device = null;
    this.rx = null;
    this.seq = 0;
    this.cap2 = false;
    this.connected = false;
    this._encoder = new TextEncoder();
    this._decoder = new TextDecoder();
    this._onDisconnect = this._onDisconnect.bind(this);
  }

  async connect() {
    if (!SUPPORTED) {
      throw new Error('This browser has no Web Bluetooth. Use Chrome or Edge on Android, macOS, Windows or Linux.');
    }

    this.device = await navigator.bluetooth.requestDevice({
      filters: [{ namePrefix: 'SafeStep' }],
      optionalServices: [SERVICE],
    });

    this.device.addEventListener('gattserverdisconnected', this._onDisconnect);

    const server = await this.device.gatt.connect();
    const service = await server.getPrimaryService(SERVICE);
    this.rx = await service.getCharacteristic(RX);

    try {
      const tx = await service.getCharacteristic(TX);
      await tx.startNotifications();
      tx.addEventListener('characteristicvaluechanged', (event) => {
        this._handleLine(this._decoder.decode(event.target.value));
      });
    } catch {
      /* Notifications are optional: writes still buzz the motors. */
    }

    this.connected = true;
    this._emit('connected', { name: this.device.name || 'SafeStep' });
    return this.device.name || 'SafeStep';
  }

  _handleLine(text) {
    for (const line of text.split('\n')) {
      const clean = line.trim();
      if (!clean) continue;
      if (clean.startsWith('CAP:')) this.cap2 = clean.includes('2');
      if (clean.startsWith('HELLO')) this._emit('hello', { text: clean });
      if (clean.startsWith('FAULT')) this._emit('fault', { text: clean });
    }
  }

  _onDisconnect() {
    this.connected = false;
    this.rx = null;
    this.cap2 = false;
    this._emit('disconnected', {});
  }

  async write(code, ttlMs = 1200) {
    if (!this.rx || !this.connected) throw new Error('The glasses are not connected.');
    const seq = this.seq;
    this.seq = (this.seq + 1) % 65536;
    const ttl = Math.min(5000, Math.max(200, Math.round(ttlMs)));
    const line = `CMD:${code}:${seq}:${ttl}\n`;
    await this.rx.writeValueWithResponse(this._encoder.encode(line));
  }

  async ping() {
    if (!this.rx || !this.connected) throw new Error('The glasses are not connected.');
    await this.rx.writeValueWithResponse(this._encoder.encode('PING\n'));
  }

  disconnect() {
    if (this.device?.gatt?.connected) this.device.gatt.disconnect();
    this.connected = false;
    this.rx = null;
  }

  _emit(type, detail) {
    this.dispatchEvent(new CustomEvent(type, { detail }));
  }
}

/**
 * Chrome needs a user gesture for the Bluetooth chooser. This keeps one tap
 * honest and returns a friendly error instead of a silent promise rejection.
 */
export function friendlyBleError(error) {
  const message = String(error?.message || error || '');
  if (message.includes('cancelled') || message.includes('chooser')) {
    return 'No glasses chosen. Switch them on, then try again.';
  }
  if (message.includes('no Web Bluetooth')) return message;
  if (message.includes('NotFoundError')) return 'No glasses found. Keep them close and switched on.';
  return message || 'The glasses could not be reached.';
}
