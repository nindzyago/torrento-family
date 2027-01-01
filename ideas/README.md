# Ideas from the app

The light bulb on the main screen lets people say what the app is missing. This small Cloudflare Worker with a D1 database
keeps the texts until the author goes through them, as in [Torrento Drive](https://github.com/nindzyago/torrento-drive).
What is sent and stored: [PRIVACY.md](../PRIVACY.md).

No key to GitHub or to Claude is needed. There are two ways to go through the ideas:

- on the page: **В GitHub** opens GitHub's form for a new issue, filled in, in your own browser;
- in Claude Code, on the computer where `npx wrangler login` was done: ask what ideas there are, choose one, and get a pull
  request. It uses `npm run ideas` (the list) and `npm run ideas -- done 12` (number 12 is dealt with), see
  [.claude/skills/ideas](../.claude/skills/ideas/SKILL.md).

## Setting it up

You need a free Cloudflare account and Node.js 22.

```bash
cd ideas
npm ci
npx wrangler login
npx wrangler deploy                       # also creates the database; prints the address
npx wrangler secret put PAGE_PASSWORD     # a long password for the page
```

The page opens at the printed address with any user name and that password.

The first deploy may write the database's id into `wrangler.jsonc`: commit it, it is not a secret.

Builds of this repository send to the address in `.github/workflows/`. The repository variable `IDEAS_URL` replaces it; a fork
needs it, and `GITHUB_REPO` in `wrangler.jsonc`, to have ideas of its own. A build made by hand has no light bulb, unless built
with `-PideasUrl=<the address>`. Strangers can send 100 ideas a day altogether.

## Working on it

`npm test` runs the tests. For the page, put `PAGE_PASSWORD=test` into `.dev.vars` and run `npm run dev`.
