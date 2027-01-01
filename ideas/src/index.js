// POST /idea           the app sends one idea; a Claude Code session starts that makes a draft pull request of it
// GET  /               the page with the ideas (password: the PAGE_PASSWORD secret, any user name)
// GET  /ideas          the list for the page            \
// POST /ideas/start    {id} a session for this one        |  these need the page's password
// POST /ideas/done     {id, done} dealt with, or not      |
// POST /ideas/delete   {id}                              /
import page from './page.html';

// uid: made by the app for each idea, so that sending it twice doesn't store it twice. It says nothing about the device.
const TABLE = `CREATE TABLE IF NOT EXISTS ideas (
  id INTEGER PRIMARY KEY, uid TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, text TEXT NOT NULL, lang TEXT NOT NULL,
  version TEXT NOT NULL, started INTEGER, session TEXT, failed TEXT, done INTEGER NOT NULL DEFAULT 0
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

/**
 * Starts the session for an idea that has none: a Claude Code routine with an API trigger, see README.md. [limit]: no more
 * than so many in a day. Returns what went wrong, or null.
 */
async function start(id, env, limit) {
  if (!env.ROUTINE_URL || !env.ROUTINE_TOKEN) return 'ROUTINE_URL and ROUTINE_TOKEN are not set';
  const now = Date.now();
  // taken and counted in one statement: every call of the routine is a session of its own, so two at once must not both get here
  const idea = await env.DB.prepare(`UPDATE ideas SET started = ?1, failed = NULL WHERE id = ?2 AND started IS NULL
    AND (?3 IS NULL OR (SELECT COUNT(*) FROM ideas WHERE started > ?4) < ?3) RETURNING id, text, lang, version`)
    .bind(now, id, limit ?? null, now - DAY).first();
  if (!idea) return 'started already, or enough for today';
  let failed;
  try {
    const answer = await fetch(env.ROUTINE_URL, {
      method: 'POST',
      headers: { Authorization: `Bearer ${env.ROUTINE_TOKEN}`, 'anthropic-version': '2026-10-21', 'Content-Type': 'application/json' },
      body: JSON.stringify({ text: JSON.stringify({ idea: idea.id, text: idea.text, language: idea.lang, version: idea.version }) }),
    });
    const body = await answer.json().catch(() => ({}));
    if (answer.ok) {
      await env.DB.prepare('UPDATE ideas SET session = ? WHERE id = ?').bind(body.claude_code_session_url ?? '', id).run();
      return null;
    }
    failed = `${answer.status} ${body.error?.message ?? ''}`.trim();
  } catch (e) {
    failed = String(e);
  }
  await env.DB.prepare('UPDATE ideas SET started = NULL, failed = ? WHERE id = ?').bind(failed.slice(0, 300), id).run();
  return failed;
}

/** {id, text, lang, version} */
async function take(request, env, ctx) {
  const body = await read(request);
  const text = clean(body?.text);
  if (!text || text.length > MAX_TEXT || !/^[\w-]{16,64}$/.test(body.id) || !/^[a-z]{2}$/.test(body.lang) || !/^\d{1,4}(\.\d{1,4}){1,3}$/.test(body.version)) return error(400, 'not an idea');
  await table(env.DB);
  const now = Date.now();
  // counted and stored in one statement, so that many at once can't get past the limit
  const added = await env.DB.prepare(`INSERT INTO ideas (uid, created, text, lang, version) SELECT ?1, ?2, ?3, ?4, ?5
    WHERE (SELECT COUNT(*) FROM ideas WHERE created > ?6) < ?7
    ON CONFLICT (uid) DO NOTHING RETURNING id`).bind(body.id, now, text, body.lang, body.version, now - DAY, MAX_A_DAY).first();
  if (added) {
    // the app doesn't wait for the session; what fails is on the page
    ctx.waitUntil(start(added.id, env, Number(env.AUTO_A_DAY) || 0));
    return json(201, {});
  }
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
    const { results } = await env.DB.prepare('SELECT id, created, text, lang, version, started, session, failed, done FROM ideas ORDER BY done, created DESC LIMIT 200').all();
    return json(200, { ideas: results });
  }
  if (request.method !== 'POST') return error(405, 'POST only');
  // the browser adds the password to requests other sites make too; those can't send JSON here
  if (!request.headers.get('Content-Type')?.startsWith('application/json')) return error(415, 'JSON only');
  const body = await read(request);
  if (!Number.isInteger(body?.id)) return error(400, 'which one?');
  if (path === '/ideas/start') {
    const failed = await start(body.id, env);
    return failed ? error(502, failed) : json(200, {});
  }
  if (path === '/ideas/delete') await env.DB.prepare('DELETE FROM ideas WHERE id = ?').bind(body.id).run();
  else if (path === '/ideas/done') await env.DB.prepare('UPDATE ideas SET done = ? WHERE id = ?').bind(body.done ? 1 : 0, body.id).run();
  else return error(404, 'not found');
  return json(200, {});
}

export default {
  async fetch(request, env, ctx) {
    const { pathname } = new URL(request.url);
    if (pathname === '/idea') {
      if (request.method !== 'POST') return error(405, 'POST only');
      if (await tooOften(request, env.IDEA_LIMITER)) return error(429, 'too often');
      return take(request, env, ctx);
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
