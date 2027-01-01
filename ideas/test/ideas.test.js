import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { unstable_startWorker } from 'wrangler';

let server;
before(async () => {
  server = await unstable_startWorker({
    config: new URL('../wrangler.jsonc', import.meta.url).pathname,
    bindings: { PAGE_PASSWORD: { type: 'plain_text', value: 'p' } },
    dev: { persist: false, watch: false, server: { port: 0 }, inspector: false, logLevel: 'error' },
  });
  await server.ready;
});
after(() => server.dispose());

// each request from an address of its own, unless a test is about the limit
let address = 0;
const from = (ip) => ({ 'CF-Connecting-IP': ip ?? `10.0.${address >> 8}.${address++ & 255}` });
const post = (path, body, headers = {}) => server.fetch('http://x' + path, { method: 'POST', headers: { ...from(), 'Content-Type': 'application/json', ...headers }, body: JSON.stringify(body) });
const password = { Authorization: 'Basic ' + Buffer.from('me:p').toString('base64') };
const page = (path, body) => (body ? post(path, body, password) : server.fetch('http://x' + path, { headers: { ...from(), ...password } }));
const list = async () => (await (await page('/ideas')).json()).ideas;
const make = (text, more) => ({ id: crypto.randomUUID(), text, lang: 'ru', version: '0.8.0', ...more });

beforeEach(async () => {
  for (const { id } of await list()) await page('/ideas/delete', { id });
});

test('an idea is stored once', async () => {
  const idea = make('Хочу карту поездок');
  assert.equal((await post('/idea', idea)).status, 201);
  assert.equal((await post('/idea', idea)).status, 201); // the app didn't hear the answer and sent it again
  const ideas = await list();
  assert.equal(ideas.length, 1);
  const form = new URL(ideas[0].form);
  assert.equal(form.origin + form.pathname, 'https://github.com/nindzyago/torrento-family/issues/new');
  assert.equal(form.searchParams.get('title'), idea.text);
});

test('the page needs the password, and other sites can’t use the browser’s', async () => {
  for (const path of ['/', '/ideas']) assert.equal((await server.fetch('http://x' + path, { headers: from() })).status, 401);
  assert.equal((await post('/ideas/delete', { id: 1 })).status, 401);
  assert.equal((await post('/ideas/delete', { id: 1 }, { ...password, 'Content-Type': 'text/plain' })).status, 415);
  assert.match(await (await page('/')).text(), /Идеи для Torrento Family/);
});

test('ideas are marked as done and deleted', async () => {
  await post('/idea', make('лишнее'));
  const [{ id }] = await list();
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

test('text from strangers stays text in the form for an issue', async () => {
  await post('/idea', make('<!-- x --> @bob ![i](http://e.com) #1 ' + 'слово '.repeat(30)));
  const form = new URL((await list())[0].form);
  assert.ok(form.searchParams.get('title').length <= 81);
  const body = form.searchParams.get('body');
  assert.ok(!/<!--|@bob|!\[|\]\(|[^\\]#1/.test(body), body);
});
