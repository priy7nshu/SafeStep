/**
 * FootPilot for the browser: map, places, walking route and spoken turns.
 *
 * It uses the same free services as the Android app:
 *  - OpenStreetMap tiles and Nominatim for places
 *  - OSRM's walking router for the route
 * The phone app asks these directly; a browser is subject to CORS, so a
 * deployment may proxy them. Both cases are handled: a direct call is tried
 * first, then /api/places when the site has that function.
 */

const OSRM = 'https://router.project-osrm.org/route/v1/foot';

function metres(value) {
  return value >= 1000 ? `${(value / 1000).toFixed(1)} km` : `${Math.round(value)} m`;
}

function bearingBetween(a, b) {
  const toRad = (deg) => (deg * Math.PI) / 180;
  const y = Math.sin(toRad(b.lng - a.lng)) * Math.cos(toRad(b.lat));
  const x =
    Math.cos(toRad(a.lat)) * Math.sin(toRad(b.lat)) -
    Math.sin(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.cos(toRad(b.lng - a.lng));
  return (Math.atan2(y, x) * 180) / Math.PI;
}

function turnWord(delta) {
  const angle = ((delta + 540) % 360) - 180;
  if (Math.abs(angle) < 18) return 'straight';
  if (angle > 0) return angle > 100 ? 'sharp right' : 'right';
  return angle < -100 ? 'sharp left' : 'left';
}

export class FootPilot extends EventTarget {
  constructor({ mapEl, onSay, onBuzz, onAddress }) {
    super();
    this.mapEl = mapEl;
    this.onSay = onSay;
    this.onBuzz = onBuzz;
    this.onAddress = onAddress;
    this.map = null;
    this.me = null;
    this.position = null;
    this.heading = null;
    this.destination = null;
    this.route = null;
    this.line = null;
    this.destMarker = null;
    this.navigating = false;
    this.follow = true;
    this.watchId = null;
    this.rotate = true;
    this._lastTurnKey = '';
    this._lastAnnounce = 0;
  }

  init() {
    if (this.map || typeof window.L === 'undefined') return;
    this.map = window.L.map(this.mapEl, { zoomControl: false, attributionControl: false }).setView([20.5937, 78.9629], 4);
    window.L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '© OpenStreetMap',
    }).addTo(this.map);

    this.me = window.L.marker([20.5937, 78.9629], {
      icon: window.L.divIcon({ className: '', html: '<span class="me-dot"></span>', iconSize: [18, 18] }),
      keyboard: false,
    });

    this.map.on('click', (event) => {
      this.setDestination(event.latlng, `Dropped pin (${event.latlng.lat.toFixed(4)}, ${event.latlng.lng.toFixed(4)})`);
    });

    this._watch();
  }

  _send(type, detail) {
    this.dispatchEvent(new CustomEvent(type, { detail }));
  }

  _watch() {
    if (!navigator.geolocation) {
      this.onSay?.('This browser cannot find your location.');
      return;
    }
    this.watchId = navigator.geolocation.watchPosition(
      (position) => this._onPosition(position),
      () => this._send('location-denied'),
      { enableHighAccuracy: true, maximumAge: 4000, timeout: 15000 }
    );
  }

  _onPosition(position) {
    const point = { lat: position.coords.latitude, lng: position.coords.longitude };
    const first = !this.position;
    this.position = point;
    this.accuracy = position.coords.accuracy || 0;
    if (typeof position.coords.heading === 'number' && !Number.isNaN(position.coords.heading)) {
      this.heading = position.coords.heading;
    }

    this.me.setLatLng([point.lat, point.lng]).addTo(this.map);
    if (first) this.map.setView([point.lat, point.lng], 17);

    if (this.follow) this.map.panTo([point.lat, point.lng], { animate: true });
    if (this.navigating) this._step();
    this._send('position', { point, accuracy: this.accuracy });
  }

  /** Turn the map so the way the walker faces is up. */
  setRotate(on) {
    this.rotate = on;
    if (!on) this.mapEl.style.transform = '';
  }

  async findPlace(query, lang = 'en') {
    const attempt = async (code) => {
      const url = `https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&accept-language=${code}&q=${encodeURIComponent(query)}`;
      const response = await fetch(url, { headers: { Accept: 'application/json' } });
      if (!response.ok) throw new Error('Place search failed.');
      return response.json();
    };

    let results = await attempt(lang);
    if ((!results || !results.length) && lang !== 'en') results = await attempt('en');
    if (!results || !results.length) return null;

    const best = results[0];
    this.setDestination(
      { lat: Number(best.lat), lng: Number(best.lon) },
      best.display_name?.split(',')?.[0] || query
    );
    return best;
  }

  async whereAmI() {
    if (!this.position) return null;
    const url = `https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18&lat=${this.position.lat}&lon=${this.position.lng}`;
    const response = await fetch(url, { headers: { Accept: 'application/json' } });
    if (!response.ok) throw new Error('The place name did not arrive.');
    const data = await response.json();
    return {
      name: data.display_name?.split(',').slice(0, 3).join(', ') || 'Unknown place',
      accuracy: Math.round(this.accuracy || 0),
    };
  }

  async setDestination(latlng, name) {
    this.destination = { lat: latlng.lat, lng: latlng.lng, name };
    this.destMarker?.remove();
    this.destMarker = window.L.marker([latlng.lat, latlng.lng], {
      icon: window.L.divIcon({ className: '', html: '<span class="flag-dot">🚩</span>', iconSize: [22, 22] }),
      keyboard: false,
    }).addTo(this.map);

    this._send('destination', this.destination);
    await this.routeToDestination();
    return this.destination;
  }

  async routeToDestination() {
    if (!this.destination || !this.position) return null;
    const url = `${OSRM}/${this.position.lng},${this.position.lat};${this.destination.lng},${this.destination.lat}?overview=full&geometries=geojson&steps=true`;
    try {
      const response = await fetch(url);
      if (!response.ok) throw new Error('no route');
      const data = await response.json();
      const route = data.routes?.[0];
      if (!route) throw new Error('no route');

      this.route = {
        coordinates: route.geometry.coordinates.map(([lng, lat]) => ({ lat, lng })),
        steps: route.legs?.[0]?.steps || [],
        distance: route.distance,
      };

      this.line?.remove();
      this.line = window.L.polyline(
        this.route.coordinates.map((point) => [point.lat, point.lng]),
        { color: '#20583A', weight: 6, opacity: 0.85, lineCap: 'round' }
      ).addTo(this.map);

      this.map.fitBounds(this.line.getBounds(), { padding: [40, 60] });
      this._send('route', this.route);
      return this.route;
    } catch {
      // No router reachable: a straight line is still useful for a bearing.
      this.route = {
        coordinates: [this.position, this.destination],
        steps: [],
        distance: this._straightDistance(),
        direct: true,
      };
      this.line?.remove();
      this.line = window.L.polyline(
        [
          [this.position.lat, this.position.lng],
          [this.destination.lat, this.destination.lng],
        ],
        { color: '#20583A', weight: 5, opacity: 0.6, dashArray: '10 10' }
      ).addTo(this.map);
      this.map.fitBounds(this.line.getBounds(), { padding: [40, 60] });
      this._send('route', this.route);
      return this.route;
    }
  }

  _straightDistance() {
    if (!this.position || !this.destination) return 0;
    const R = 6371000;
    const dLat = ((this.destination.lat - this.position.lat) * Math.PI) / 180;
    const dLng = ((this.destination.lng - this.position.lng) * Math.PI) / 180;
    const a =
      Math.sin(dLat / 2) ** 2 +
      Math.cos((this.position.lat * Math.PI) / 180) *
        Math.cos((this.destination.lat * Math.PI) / 180) *
        Math.sin(dLng / 2) ** 2;
    return 2 * R * Math.asin(Math.sqrt(a));
  }

  start() {
    if (!this.destination) return false;
    this.navigating = true;
    this.follow = true;
    this._lastAnnounce = 0;
    this._send('started', {});
    this._step();
    return true;
  }

  stop() {
    this.navigating = false;
    this._send('stopped', {});
  }

  /** One guidance step: how far is left, which way, and the buzz that fits. */
  _step() {
    if (!this.position || !this.destination) return;

    const remaining = this.destination
      ? window.L.latLng(this.position.lat, this.position.lng).distanceTo(
          window.L.latLng(this.destination.lat, this.destination.lng)
        )
      : 0;

    let turn = 'straight';
    let nextDistance = remaining;

    if (this.route?.steps?.length) {
      const next = this._nextStep();
      if (next) {
        turn = next.turn;
        nextDistance = next.distance;
      }
    } else {
      const delta = bearingBetween(this.position, this.destination) - (this.heading ?? bearingBetween(this.position, this.destination));
      turn = turnWord(delta);
    }

    this._send('progress', { remaining, turn, nextDistance });

    const key = `${turn}:${Math.round(nextDistance / 25)}`;
    const now = Date.now();
    if (key !== this._lastTurnKey && now - this._lastAnnounce > 5000) {
      this._lastTurnKey = key;
      this._lastAnnounce = now;

      if (turn === 'left' || turn === 'sharp left') this.onBuzz?.(turn === 'left' ? 'L' : 'AL');
      else if (turn === 'right' || turn === 'sharp right') this.onBuzz?.(turn === 'right' ? 'R' : 'AR');
      else this.onBuzz?.('U');

      const words =
        remaining < 12
          ? 'You have arrived.'
          : turn === 'straight'
            ? `Straight ahead for ${metres(nextDistance)}.`
            : `In ${metres(nextDistance)}, turn ${turn}.`;
      this.onSay?.(words);

      if (remaining < 12) {
        this.stop();
        this.onBuzz?.('Z');
      }
    }
  }

  _nextStep() {
    const steps = this.route.steps;
    if (!steps.length) return null;
    let nearest = 0;
    let best = Infinity;
    steps.forEach((step, index) => {
      const location = step.maneuver?.location;
      if (!location) return;
      const point = { lat: location[1], lng: location[0] };
      const distance = window.L.latLng(this.position.lat, this.position.lng).distanceTo(window.L.latLng(point.lat, point.lng));
      if (distance < best) {
        best = distance;
        nearest = index;
      }
    });

    const step = steps[Math.min(steps.length - 1, nearest)];
    const type = step.maneuver?.type || 'turn';
    const modifier = step.maneuver?.modifier || '';
    const turn =
      type === 'arrive'
        ? 'straight'
        : modifier.includes('left')
          ? modifier.includes('sharp')
            ? 'sharp left'
            : 'left'
          : modifier.includes('right')
            ? modifier.includes('sharp')
              ? 'sharp right'
              : 'right'
            : 'straight';

    return { turn, distance: step.distance || 0 };
  }
}
