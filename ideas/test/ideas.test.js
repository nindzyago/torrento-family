import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { after, before, beforeEach, test } from 'node:test';
import { unstable_startWorker } from 'wrangler';

// stands in for the routine of Claude Code
const fired = [];
let status = 200;
const routine = createServer((request, response) => {
  let raw = '';
  request.on('data', (d) => (raw += d)).on('end', () => {
    fired.push({ token: request.headers.authorization, ...JSON.parse(raw) });
    response.writeHead(status, { 'Content-Type': 'application/json' });
    response.end(JSON.stringify(status === 200 ? { claude_code_session_url: 'https://claude.ai/code/session_1' } : { error: { message: 'no' } }));
  });
});

let server;
before(async () => {
  await new Promise((r) => routine.listen(0, '127.0.0.1', r));
  const text = (value) => ({ type: 'plain_text', value });
  server = await unstable_startWorker({
    config: new URL('../wrangler.jsonc', import.meta.url).pathname,
    bindings: { PAGE_PASSWORD: text('p'), ROUTINE_URL: text(`http://127.0.0.1:${routine.address().port}/fire`), ROUTINE_TOKEN: text('t') },
    dev: { persist: false, watch: false, server: { port: 0 }, inspector: false, logLevel: 'error' },
  });
  await server.ready;
});
after(async () => {
  await server.dispose();
  routine.close();
});

// each request from an address of its own, unless a test is about the limit
let address = 0;
const from = (ip) => ({ 'CF-Connecting-IP': ip ?? `10.0.${address >> 8}.${address++ & 255}` });
const post = (path, body, headers = {}) => server.fetch('http://x' + path, { method: 'POST', headers: { ...from(), 'Content-Type': 'application/json', ...headers }, body: JSON.stringify(body) });
const password = { Authorization: 'Basic ' + Buffer.from('me:p').toString('base64') };
const page = (path, body) => (body ? post(path, body, password) : server.fetch('http://x' + path, { headers: { ...from(), ...password } }));
const list = async () => (await (await page('/ideas')).json()).ideas;
const make = (text, more) => ({ id: crypto.randomUUID(), text, lang: 'ru', version: '0.8.0', ...more });
/** The session starts after the app has its answer. */
async function settled(text, done) {
  for (let i = 0; i < 100; i++) {
    const idea = (await list()).find((x) => x.text === text);
    if (idea && done(idea)) return idea;
    await new Promise((r) => setTimeout(r, 20));
  }
  assert.fail('nothing happened to: ' + text);
}

beforeEach(async () => {
  status = 200;
  for (const { id } of await list()) await page('/ideas/delete', { id });
  fired.length = 0;
});

test('an idea is stored once and starts one session', async () => {
  const idea = make('Хочу карту поездок');
  assert.equal((await post('/idea', idea)).status, 201);
  assert.equal((await post('/idea', idea)).status, 201); // the app didn't hear the answer and sent it again
  const stored = await settled(idea.text, (i) => i.session);
  assert.equal(stored.session, 'https://claude.ai/code/session_1');
  assert.equal((await list()).length, 1);
  assert.equal(fired.length, 1);
  assert.equal(fired[0].token, 'Bearer t');
  assert.deepEqual(JSON.parse(fired[0].text), { idea: stored.id, text: idea.text, language: 'ru', version: '0.8.0' });
  // the button can't start it a second time
  assert.equal((await page('/ideas/start', { id: stored.id })).status, 502);
  assert.equal(fired.length, 1);
});

test('only a few sessions a day start by themselves, the rest wait for the button', async () => {
  for (const n of [1, 2, 3]) {
    await post('/idea', make('идея ' + n));
    await settled('идея ' + n, (i) => i.session);
  }
  await post('/idea', make('идея 4'));
  await new Promise((r) => setTimeout(r, 200));
  const waiting = await settled('идея 4', () => true);
  assert.equal(waiting.started, null);
  assert.equal(fired.length, 3);
  assert.equal((await page('/ideas/start', { id: waiting.id })).status, 200);
  assert.equal(fired.length, 4);
});

test('a session that did not start can be started later', async () => {
  status = 429;
  await post('/idea', make('позже'));
  const idea = await settled('позже', (i) => i.failed);
  assert.deepEqual([idea.failed, idea.started], ['429 no', null]);
  status = 200;
  assert.equal((await page('/ideas/start', { id: idea.id })).status, 200);
  assert.equal((await settled('позже', (i) => i.session)).failed, null);
});

test('the page needs the password, and other sites can’t use the browser’s', async () => {
  for (const path of ['/', '/ideas']) assert.equal((await server.fetch('http://x' + path, { headers: from() })).status, 401);
  assert.equal((await post('/ideas/start', { id: 1 })).status, 401);
  assert.equal((await post('/ideas/start', { id: 1 }, { ...password, 'Content-Type': 'text/plain' })).status, 415);
  assert.match(await (await page('/')).text(), /Идеи для Torrento Family/);
});

test('ideas are marked as done and deleted', async () => {
  await post('/idea', make('лишнее'));
  const { id } = await settled('лишнее', (i) => i.session);
  await page('/ideas/done', { id, done: true });
  assert.equal((await list())[0].done, 1);
  await page('/ideas/delete', { id });
  assert.equal((await list()).length, 0);
});

test('what isn’t an idea is refused', async () => {
  for (const bad of [make(''), make(' \u200b '), make('я'.repeat(501)), make('x', { id: 'short' }), make('x', { lang: 'russian' }), make('x', { version: 'x' }), null, []]) {
    assert.equal((await post('/idea', bad)).status, 400);
  }
  assert.equal((await post('/idea', make('x'.repeat(20_000)))).status, 400);
  assert.equal((await server.fetch('http://x/idea', { headers: from() })).status, 405);
  assert.equal(fired.length, 0);
});

test('one address has a limit a minute, all together one a day', async () => {
  const same = from('10.9.9.9');
  const quick = [];
  for (let i = 0; i < 7; i++) quick.push((await post('/idea', make('часто'), same)).status);
  assert.ok(quick.includes(429));
  let last;
  for (let i = 0; i < 101; i++) last = await post('/idea', make('много ' + i));
  assert.equal(last.status, 429);
});

test('invisible characters do not get through', async () => {
  await post('/idea', make('a\u0000b\u202ec\n\n d\u{e0041}'));
  assert.equal((await list())[0].text, 'abc d');
});
