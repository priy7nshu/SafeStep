/**
 * The camera and the on-device obstacle model.
 *
 * The Android app runs an EfficientDet Lite TFLite model. A browser cannot load
 * that file directly, so this version runs the same kind of lightweight model
 * through TensorFlow.js (COCO-SSD). It runs on this device: no frame is sent to
 * a server. Distances are rough — the height of the box compared with the frame
 * — and are only meant to separate "far" from "close".
 */

const TF_URL = 'https://cdn.jsdelivr.net/npm/@tensorflow/tfjs@4.20.0/dist/tf.min.js';
const MODEL_URL = 'https://cdn.jsdelivr.net/npm/@tensorflow-models/coco-ssd@2.2.3/dist/coco-ssd.min.js';

const VEHICLES = new Set(['car', 'truck', 'bus', 'motorcycle', 'bicycle', 'train']);
const ANIMALS = new Set(['dog', 'cat', 'bird', 'horse', 'sheep', 'cow', 'bear', 'elephant', 'zebra', 'giraffe']);
const PEOPLE = new Set(['person']);

/** Rough real height of a thing, in metres, used for the distance guess. */
const REAL_HEIGHT = { person: 1.7, car: 1.5, truck: 2.6, bus: 3, motorcycle: 1.2, bicycle: 1.1, default: 1.2 };

let modelPromise = null;

function loadScript(src) {
  return new Promise((resolve, reject) => {
    if (document.querySelector(`script[src="${src}"]`)) return resolve();
    const script = document.createElement('script');
    script.src = src;
    script.async = true;
    script.onload = () => resolve();
    script.onerror = () => reject(new Error(`Could not load ${src}`));
    document.head.appendChild(script);
  });
}

async function loadModel() {
  if (!modelPromise) {
    modelPromise = (async () => {
      await loadScript(TF_URL);
      await loadScript(MODEL_URL);
      const tf = window.tf;
      const cocoSsd = window.cocoSsd;
      if (!tf || !cocoSsd) throw new Error('The on-device model did not load.');
      return cocoSsd.load({ base: 'lite_mobilenet_v2' });
    })().catch((error) => {
      modelPromise = null;
      throw error;
    });
  }
  return modelPromise;
}

export class Vision {
  constructor({ video, canvas, onHazard }) {
    this.video = video;
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d');
    this.onHazard = onHazard;
    this.stream = null;
    this.running = false;
    this.detecting = false;
    this.model = null;
    this.lastSeen = [];
    this._loop = null;
    this._lastSpoken = new Map();
  }

  get isRunning() {
    return this.running;
  }

  async start() {
    if (this.running) return true;
    if (!navigator.mediaDevices?.getUserMedia) {
      throw new Error('This browser cannot open a camera.');
    }

    this.stream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: { ideal: 'environment' }, width: { ideal: 1280 }, height: { ideal: 960 } },
      audio: false,
    });

    this.video.srcObject = this.stream;
    await this.video.play().catch(() => {});
    this.running = true;
    this._resize();
    window.addEventListener('resize', this._resize);

    try {
      this.model = await loadModel();
      this.detecting = true;
    } catch {
      this.detecting = false;
    }

    this._loop = window.setInterval(() => this._tick(), 450);
    return true;
  }

  _resize = () => {
    const rect = this.video.getBoundingClientRect();
    const ratio = Math.min(window.devicePixelRatio || 1, 2);
    this.canvas.width = Math.max(1, Math.round(rect.width * ratio));
    this.canvas.height = Math.max(1, Math.round(rect.height * ratio));
  };

  async _tick() {
    if (!this.running || !this.detecting || !this.model || this.video.readyState < 2) return;

    let predictions = [];
    try {
      predictions = await this.model.detect(this.video, 12, 0.45);
    } catch {
      return;
    }

    const height = this.video.videoHeight || 1;
    const seen = predictions.map((prediction) => {
      const [x, y, w, h] = prediction.bbox;
      const hint = REAL_HEIGHT[prediction.class] || REAL_HEIGHT.default;
      const fraction = Math.max(0.02, h / height);
      const distance = Math.min(12, Math.max(0.5, (hint * 0.55) / fraction));
      return {
        label: this._category(prediction.class),
        rawLabel: prediction.class,
        score: prediction.score,
        distance,
        box: { x, y, w, h },
        frame: { width: this.video.videoWidth, height: this.video.videoHeight },
      };
    });

    seen.sort((a, b) => a.distance - b.distance);
    this.lastSeen = seen;
    this._draw(seen);
    this._report(seen);
  }

  _category(label) {
    if (VEHICLES.has(label)) return 'vehicle';
    if (PEOPLE.has(label)) return 'person';
    if (ANIMALS.has(label)) return 'animal';
    return 'obstacle';
  }

  _draw(seen) {
    const ctx = this.ctx;
    const { width, height } = this.canvas;
    ctx.clearRect(0, 0, width, height);
    if (!seen.length) return;

    const scaleX = width / (this.video.videoWidth || 1);
    const scaleY = height / (this.video.videoHeight || 1);

    for (const item of seen) {
      const { x, y, w, h } = item.box;
      const near = item.distance <= 1.2;
      const close = item.distance <= 2.2;
      ctx.lineWidth = Math.max(2, width / 240);
      ctx.strokeStyle = near ? '#e2483b' : close ? '#e09b2b' : '#3e8b5c';
      ctx.fillStyle = 'rgba(255,255,255,0.9)';
      ctx.strokeRect(x * scaleX, y * scaleY, w * scaleX, h * scaleY);

      const label = `${item.rawLabel} · ${item.distance.toFixed(1)} m`;
      ctx.font = `600 ${Math.max(12, Math.round(width / 34))}px Inter, system-ui, sans-serif`;
      const padding = 6;
      const textWidth = ctx.measureText(label).width;
      const boxHeight = Math.max(18, Math.round(width / 26));
      const boxY = Math.max(0, y * scaleY - boxHeight);
      ctx.fillStyle = 'rgba(255,255,255,0.92)';
      ctx.fillRect(x * scaleX, boxY, textWidth + padding * 2, boxHeight);
      ctx.fillStyle = near ? '#8c2222' : close ? '#8a5a09' : '#20583a';
      ctx.fillText(label, x * scaleX + padding, boxY + boxHeight - 5);
    }
  }

  _report(seen) {
    const nearest = seen[0];
    if (!nearest) return;

    const key = nearest.label;
    const now = Date.now();
    const last = this._lastSpoken.get(key) || 0;
    // One spoken warning per category every 3 s: repeated words stop being heard.
    if (now - last < 3000) return;
    this._lastSpoken.set(key, now);
    this.onHazard?.(nearest, seen);
  }

  describe() {
    const seen = this.lastSeen;
    if (!seen.length) return 'Nothing in front of me right now.';
    const parts = seen.slice(0, 4).map((item) => `${item.rawLabel}, about ${item.distance.toFixed(0)} metres`);
    return parts.join('. ');
  }

  stop() {
    if (this._loop) window.clearInterval(this._loop);
    this._loop = null;
    window.removeEventListener('resize', this._resize);
    this.stream?.getTracks().forEach((track) => track.stop());
    this.stream = null;
    this.running = false;
    this.detecting = false;
    this.lastSeen = [];
    this.ctx?.clearRect(0, 0, this.canvas.width, this.canvas.height);
  }
}
