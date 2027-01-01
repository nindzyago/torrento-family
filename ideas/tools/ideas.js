// The ideas from the app, for Claude Code or a terminal. Reads the database through wrangler's own sign-in (npx wrangler login).
//   npm run ideas              those not dealt with yet
//   npm run ideas -- all       all of them
//   npm run ideas -- done 12   number 12 is dealt with
import { execFileSync } from 'node:child_process';

const [what, id] = process.argv.slice(2);
let sql;
if (!what || what === 'all') {
  sql = `SELECT id, date(created / 1000, 'unixepoch') AS day, version, lang, done, text FROM ideas ${what ? '' : 'WHERE done = 0'} ORDER BY created`;
} else if (what === 'done' && /^\d+$/.test(id)) {
  sql = `UPDATE ideas SET done = 1 WHERE id = ${id} RETURNING id`;
} else {
  console.error('npm run ideas [-- all | -- done <number>]');
  process.exit(2);
}

let out;
try {
  // --local: the database of npm run dev, for trying this out
  const where = process.env.IDEAS_LOCAL ? '--local' : '--remote';
  out = execFileSync('npx', ['wrangler', 'd1', 'execute', 'DB', where, '--json', '--command', sql], { cwd: new URL('..', import.meta.url), encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
} catch (e) {
  const said = `${e.stdout ?? ''}${e.stderr ?? ''}`;
  if (/no such table/.test(said)) { console.log('No ideas yet.'); process.exit(0); }
  console.error(said || e.message);
  process.exit(1);
}
const [{ results }] = JSON.parse(out.slice(out.indexOf('[')));
if (what === 'done') console.log(results.length ? `${id}: done` : `No idea number ${id}.`);
else if (!results.length) console.log('No ideas waiting.');
// one JSON object a line: an idea can't pass itself off as another line
else for (const r of results) console.log(JSON.stringify(r));
