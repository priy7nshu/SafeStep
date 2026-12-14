/**
 * The buzz codes from docs/PROTOCOL.md.
 *
 * The glasses play the rhythm; this table only says how long a warning stays
 * valid and which code matches which hazard. When no glasses are connected the
 * browser vibrates the phone with its own short pattern, so the wearer still
 * gets a signal.
 */

const TTL = {
  D: 900,
  V: 1200,
  W: 1200,
  O: 1200,
  P: 1200,
  A: 1200,
  C: 700,
  Q: 900,
  K: 2000,
  G: 1200,
  L: 800,
  R: 800,
  AL: 400,
  AR: 400,
  N: 800,
  Z: 1200,
};

/** What each label from the on-device model should feel like. */
const HAZARD_CODES = {
  vehicle: 'V',
  person: 'P',
  animal: 'A',
  obstacle: 'O',
};

const VIBRATE = {
  D: [80, 80, 80, 80, 80, 80, 80, 80, 80, 80, 80],
  V: [110, 90, 110, 90, 110, 90, 110],
  W: [600, 250, 600],
  O: [320, 160, 320, 160, 320],
  P: [140, 90, 140, 90, 140, 300],
  A: [160, 120, 160, 120, 160],
  C: [130, 160, 130],
  Q: [180, 140, 180, 140, 180],
  G: [800],
  L: [600, 200, 600],
  R: [600, 200, 600],
  AL: [140],
  AR: [140],
  N: [600, 200, 600],
  Z: [600, 180, 140],
};

export function codeFor(label) {
  return HAZARD_CODES[label] || null;
}

export function ttlFor(code) {
  return TTL[code] || 1200;
}

/**
 * Buzz one pattern.
 * @param {string} code one of the PROTOCOL codes
 * @param {{glasses?: object|null, vibrate?: boolean}} options
 */
export async function buzz(code, { glasses = null, vibrate = true } = {}) {
  let sentToGlasses = false;

  if (glasses?.connected) {
    try {
      await glasses.write(code, ttlFor(code));
      sentToGlasses = true;
    } catch {
      sentToGlasses = false;
    }
  }

  if (!sentToGlasses && vibrate && navigator.vibrate) {
    const pattern = VIBRATE[code];
    if (pattern) navigator.vibrate(pattern);
  }

  return sentToGlasses;
}
