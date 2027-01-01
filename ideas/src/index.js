// What people ask for from the app: said into the remote, read by the author on the page or by Claude Code (tools/ideas.js),
// and made into GitHub issues from the author's own browser, so the server holds no key to anything.
//
// POST /idea           the app sends one idea
// GET  /               the page with the ideas (password: the PAGE_PASSWORD secret, any user name)
// GET  /ideas          the list for the page            \
// POST /ideas/done     {id, done} dealt with, or not      |  these need the page's password
// POST /ideas/delete   {id}                              /
import page from './page.html';

// uid: made by the app for each idea, so that sending it twice doesn't store it twice. It says nothing about the device.
const TABLE = `CREATE TABLE IF NOT EXISTS ideas (
  id INTEGER PRIMARY KEY, uid TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, text TEXT NOT NULL, lang TEXT NOT NULL,
  version TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0
)`;
const MAX_TEXT = 500;
const MAX_BODY = 8 * 1024;
/** From everybody together. */
const MAX_A_DAY = 100;
const DAY = 24 * 60 * 60 * 1000;

let ready = false;
async function table(db) {
  if (!ready) await db.prepare(TABLE).run();
  ready = true;
}

const json = (status, body) => Response.json(body, { status, headers: { 'Cache-Control': 'no-store' } });
const error = (status, message) => json(status, { error: message });

async function read(request) {
  const raw = await request.text();
  if (raw.length > MAX_BODY) return null;
  try {
    const body = JSON.parse(raw);
    return body && typeof body === 'object' ? body : null;
  } catch { return null; }
}

/** One line of visible text: no control characters and none of the invisible ones that can hide words from a reader. */
function clean(text) {
  if (typeof text !== 'string') return '';
  return text.normalize('NFC').replace(/\s+/g, ' ').replace(/[\p{Cc}\p{Cf}\p{Co}\p{Cn}\p{Cs}]/gu, '').trim();
}

/** The sender's address only limits how often it may ask. It is not stored or logged. */
async function tooOften(request, limiter) {
  const { success } = await limiter.limit({ key: request.headers.get('CF-Connecting-IP') ?? '' });
  return !success;
}

/** GitHub's form for a new issue, filled in. The idea is shown exactly as said: nothing in it becomes a mention, a link, a picture or hidden markup. */
function issueForm(repo, { text, lang, version }) {
  const short = text.length <= 80 ? text : text.slice(0, 80).replace(/\s+\S*$/, '') + '…';
  const plain = text.replace(/[\\`*_{}[\]()<>#+\-.!|~:&$]/g, '\\$&').replace(/@/g, '@\u200b');
  const body = `> ${plain}\n\nSaid in the app, version ${version}, language: ${lang}.`;
  return `https://github.com/${repo}/issues/new?${new URLSearchParams({ title: short, body })}`;
}

/** {id, text, lang, version} */
async function take(request, env) {
  const body = await read(request);
  const text = clean(body?.text);
  if (!text || text.length > MAX_TEXT || !/^[\w-]{16,64}$/.test(body.id) || !/^[a-z]{2}$/.test(body.lang) || !/^\d{1,4}(\.\d{1,4}){1,3}$/.test(body.version)) return error(400, 'not an idea');
  await table(env.DB);
  const now = Date.now();
  // counted and stored in one statement, so that many at once can't get past the limit
  await env.DB.prepare(`INSERT INTO ideas (uid, created, text, lang, version) SELECT ?1, ?2, ?3, ?4, ?5
    WHERE (SELECT COUNT(*) FROM ideas WHERE created > ?6) < ?7
    ON CONFLICT (uid) DO NOTHING`).bind(body.id, now, text, body.lang, body.version, now - DAY, MAX_A_DAY).run();
  const stored = await env.DB.prepare('SELECT 1 FROM ideas WHERE uid = ?').bind(body.id).first();
  return stored ? json(201, {}) : error(429, 'too many today');
}

async function allowed(request, env) {
  const [scheme, value] = (request.headers.get('Authorization') ?? '').split(' ');
  if (scheme !== 'Basic' || !value) return false;
  let given;
  try { given = new TextDecoder().decode(Uint8Array.from(atob(value), (c) => c.charCodeAt(0))); } catch { return false; }
  const hash = (s) => crypto.subtle.digest('SHA-256', new TextEncoder().encode(s));
  const [a, b] = await Promise.all([hash(given.slice(given.indexOf(':') + 1)), hash(env.PAGE_PASSWORD)]);
  return crypto.subtle.timingSafeEqual(a, b);
}

/** The page's own requests; the caller has checked the password. */
async function manage(path, request, env) {
  await table(env.DB);
  if (path === '/ideas') {
    if (request.method !== 'GET') return error(405, 'GET only');
    const { results } = await env.DB.prepare('SELECT id, created, text, lang, version, done FROM ideas ORDER BY done, created DESC LIMIT 200').all();
    return json(200, { ideas: results.map((i) => ({ ...i, form: issueForm(env.GITHUB_REPO, i) })) });
  }
  if (request.method !== 'POST') return error(405, 'POST only');
  // the browser adds the password to requests other sites make too; those can't send JSON here
  if (!request.headers.get('Content-Type')?.startsWith('application/json')) return error(415, 'JSON only');
  const body = await read(request);
  if (!Number.isInteger(body?.id)) return error(400, 'which one?');
  if (path === '/ideas/delete') await env.DB.prepare('DELETE FROM ideas WHERE id = ?').bind(body.id).run();
  else if (path === '/ideas/done') await env.DB.prepare('UPDATE ideas SET done = ? WHERE id = ?').bind(body.done ? 1 : 0, body.id).run();
  else return error(404, 'not found');
  return json(200, {});
}

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);
    if (pathname === '/idea') {
      if (request.method !== 'POST') return error(405, 'POST only');
      if (await tooOften(request, env.IDEA_LIMITER)) return error(429, 'too often');
      return take(request, env);
    }
    if (pathname !== '/' && pathname !== '/ideas' && !pathname.startsWith('/ideas/')) return error(404, 'not found');
    if (!env.PAGE_PASSWORD) return error(503, 'Set a password first: npx wrangler secret put PAGE_PASSWORD');
    if (await tooOften(request, env.PAGE_LIMITER)) return error(429, 'too often');
    if (!(await allowed(request, env))) return new Response('password needed', { status: 401, headers: { 'WWW-Authenticate': 'Basic realm="Torrento Family", charset="UTF-8"' } });
    if (pathname !== '/') return manage(pathname, request, env);
    return new Response(page, {
      headers: {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
        'Referrer-Policy': 'no-referrer',
        'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'",
      },
    });
  },
};
