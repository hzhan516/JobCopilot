# Frontend Core (React 19 / Vite 7 / TypeScript)

## Entry & Build
- Entry: `src/main.tsx` -> `src/App.tsx` (React Router routes, auth guard, `AdminRoute`, `MainLayout`).
- Path alias `@` -> `frontend/src` (configured in `vite.config.ts`, `vitest.config.ts`, `tsconfig`).
- `base: '/'` so deep links (`/jobs/:id`) resolve assets; `__APP_VERSION__` global injected from `VITE_APP_VERSION`.
- `kimi-plugin-inspect-react` `inspectAttr()` runs only in dev (`command === 'serve'`).
- Dev server proxies `/api` -> `http://localhost:8080`. In Docker, `VITE_API_BASE_URL` must be empty/relative so Nginx proxies `/api` and `/health`.

## Directory Layout (`src/`)
- `pages/{feature}/`: route-level pages (`auth/`, `resumes/`, `jobs/`, `chat/`, `tracking/`, `profile/`, `admin/`).
- `components/{feature}/`: feature components; `components/ui/`: shadcn/ui primitives (Radix + Tailwind, `components.json`); `components/layout/`: `MainLayout`, `ErrorBoundary`.
- `services/`: `api.ts` exports `apiClient` (Axios: JWT attach, 401 refresh/redirect, `Accept-Language`, transient GET retry, 30s timeout); `*Service.ts` are plain exported functions/objects.
- `store/*.store.ts`: Zustand stores (`resume`, `job`, `profile`, `language`, `admin`).
- `hooks/`: shared hooks (`useAuth`, `useIsMobile`, `useTimeZone`).
- `i18n/` + `locales/{en,zh-CN,zh-TW}.json`: i18next setup and translations.

## Testing & Linting
- Vitest + happy-dom, `globals: true`, setup `src/test/setup.ts`; co-located `src/**/*.{test,spec}.{ts,tsx}`.
- Coverage (v8) excludes `src/components/ui/**`, `src/test/**`, `src/main.tsx`, `src/App.tsx`, `**/*.d.ts`.
- Mock API at the service layer (not Axios).
- ESLint relaxes `no-explicit-any`, `no-unused-vars`, `ban-ts-comment` for `**/*.test.{ts,tsx}`; `react-hooks/exhaustive-deps` and `no-console` (except error/warn/info) are warnings.
