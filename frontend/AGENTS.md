# frontend/AGENTS.md

React 19, Vite 7, TypeScript, Tailwind, Vitest, Playwright. Root rules in [../AGENTS.md](../AGENTS.md) apply.

## Layout

- `src/pages/`: route-level pages. `src/components/`: reusable UI (`components.json` configures shadcn-style components).
- `src/services/`: API clients. `src/store/`: client state. `src/hooks/`, `src/lib/`, `src/utils/`: shared helpers.
- `src/i18n/` and `src/locales/{en,zh-CN,zh-TW}.json`: translations.
- `acceptance/`: Playwright acceptance tests (`npm run test:e2e:acceptance`).

## Rules

- Every user-facing string goes through i18n and exists in all three locale files; `src/locales/i18nParity.test.ts` enforces this.
- Call the backend only through `src/services/` via the `/api` proxy. Never store refresh tokens in `localStorage`; the backend sets an HttpOnly cookie.
- Colocate tests as `*.test.tsx` next to the component.
- Formatting follows `prettier.config.js`; linting follows `eslint.config.js`.
- `/account-deletion` is public on purpose: the account being removed cannot sign in and follows progress through an HttpOnly cookie. Never put that secret or a user id in the URL or in storage.
- Admin pages show failures with `adminErrorMessage` (`src/utils/adminError.ts`): stale or unknown data is labelled, never shown as healthy or empty.
- `nginx.conf` proxies through a variable so a restarted backend is resolved again; keep `resolver.conf.template` with it.
- Check admin changes in a real browser against a running stack; unit tests do not cover routing and load timing.

## Verify

```bash
npm run lint && npm run type-check && npm run test:run
```
