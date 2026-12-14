/**
 * Vercel serverless function: a small Gemini proxy for the web app.
 *
 * The Android app asks Gemini directly from the phone with the user's own key.
 * A website cannot hide a key, so this function keeps GEMINI_API_KEY on the
 * server. If the key is absent, the app falls back to keyword commands, which
 * need no key at all.
 *
 * POST /api/assistant  { "prompt": "what is in front of me", "lang": "en" }
 */

const MODEL = process.env.GEMINI_MODEL || 'gemini-2.0-flash';
const ENDPOINT = `https://generativelanguage.googleapis.com/v1beta/models/${MODEL}:generateContent`;

const ALLOWED = [
  'where am i',
  'what is in front of me',
  'where should i go',
  'start walking',
  'stop walking',
  'camera on',
  'camera off',
  'battery',
  'safe step off',
  'safe step on',
  'connect the glasses',
  'help',
];

const SYSTEM = [
  'You are the SafeStep assistant for a blind or low-vision walker.',
  'Answer in one short sentence, in the language of the request.',
  'Never claim a traffic light colour. Never say it is safe to cross.',
  'You may only pick one of these actions, or none:',
  ALLOWED.join('; '),
  'Return JSON only: {"reply": "...", "action": "<one action or empty>"}.',
].join(' ');

export default async function handler(request, response) {
  response.setHeader('Access-Control-Allow-Origin', '*');
  response.setHeader('Cache-Control', 'no-store');

  if (request.method === 'OPTIONS') {
    response.status(204).end();
    return;
  }
  if (request.method !== 'POST') {
    response.status(405).json({ error: 'Use POST.' });
    return;
  }

  const key = process.env.GEMINI_API_KEY;
  if (!key) {
    response.status(503).json({ error: 'No server key. Set GEMINI_API_KEY in Vercel.' });
    return;
  }

  const prompt = String(request.body?.prompt || '').slice(0, 400).trim();
  const lang = String(request.body?.lang || 'en').slice(0, 5);
  if (!prompt) {
    response.status(400).json({ error: 'The prompt is empty.' });
    return;
  }

  try {
    const upstream = await fetch(`${ENDPOINT}?key=${encodeURIComponent(key)}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        systemInstruction: { parts: [{ text: SYSTEM }] },
        contents: [{ role: 'user', parts: [{ text: `Language: ${lang}. Command: ${prompt}` }] }],
        generationConfig: { temperature: 0.2, maxOutputTokens: 120 },
      }),
    });

    const data = await upstream.json();
    if (!upstream.ok) {
      response.status(upstream.status).json({ error: data?.error?.message || 'Gemini refused the request.' });
      return;
    }

    const text = data?.candidates?.[0]?.content?.parts?.map((part) => part.text).join('') || '';
    const match = text.match(/\{[\s\S]*\}/);
    const parsed = match ? JSON.parse(match[0]) : { reply: text, action: '' };

    response.status(200).json({
      reply: String(parsed.reply || '').slice(0, 300),
      action: ALLOWED.includes(String(parsed.action || '').trim()) ? parsed.action.trim() : '',
    });
  } catch {
    response.status(502).json({ error: 'The assistant could not be reached.' });
  }
}
