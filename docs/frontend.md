# Frontend: Commerce Console (Angular)

The web interface of the project: a back-office console for customers, accounts, products and
orders. It uses only the real backend APIs, through the API gateway. It contains no mock data
and no business rules of its own.

- [1. Technology stack](#1-technology-stack)
- [2. How it talks to the backend](#2-how-it-talks-to-the-backend)
- [3. Architecture and project structure](#3-architecture-and-project-structure)
- [4. Features and business rules](#4-features-and-business-rules)
- [5. Running it](#5-running-it)
- [6. Tests](#6-tests)
- [7. Docker integration](#7-docker-integration)
- [8. Limitations](#8-limitations)

---

## 1. Technology stack

| Area | Choice |
|---|---|
| Framework | Angular 22: standalone components, signals, zoneless change detection, `OnPush` everywhere |
| Language | TypeScript 6, `strict` + `strictTemplates`, no `any` |
| Data loading | `HttpClient` + `rxResource` (signals) + RxJS |
| Forms | Reactive Forms (typed `FormGroup` / `FormArray`) |
| UI | Angular Material 22 (Material 3 theme), Tailwind CSS 4 for layout utilities |
| Fonts / icons | Inter and Material Icons, both **self-hosted** (npm packages), so no CDN calls |
| Unit tests | Vitest + jsdom (`ng test`), `HttpTestingController` |
| End-to-end tests | Playwright (Chromium), against the running Docker stack |
| Production server | Nginx (unprivileged image), multi-stage Docker build |

## 2. How it talks to the backend

```mermaid
flowchart LR
    browser([Browser]) -->|"http://localhost:4200"| nginx["frontend<br/>Nginx :8080"]
    nginx -->|"static files (/, /orders/5, ...)"| files[(Angular bundle)]
    nginx -->|"/api/* (prefix removed)"| gw["gateway-service :8080"]
    gw --> acc[account] & cus[customer] & prd[product] & ord[order]
```

- The application calls **`/api/...` on its own origin**. Nginx removes `/api` and forwards to
  the gateway: `GET /api/order/5` becomes `GET http://gateway-service:8080/order/5`. The browser
  sees a single origin, so the gateway needs no CORS setup, and no backend host name or port is
  compiled into the bundle.
- The base URL comes from `src/environments/environment.ts` (`apiBaseUrl: '/api'`) and is
  provided through the `API_BASE_URL` injection token. The gateway address is an environment
  variable of the container (`GATEWAY_UPSTREAM`, default `gateway-service:8080`).
- With `ng serve`, `proxy.conf.json` does the same thing towards `localhost:8080`.
- The top bar shows the gateway status. It calls `GET /api/actuator/health`, the gateway's own
  health endpoint, every 60 s.

Endpoints used (all of them exist in the services, see [gateway.md](gateway.md) §4.3):

| Resource | Calls |
|---|---|
| customers | `GET /customer/`, `GET /customer/{id}`, `GET /customer/withAccounts/{id}`, `POST /customer/`, `PUT /customer/`, `DELETE /customer/{id}` |
| accounts | `GET /account/`, `GET /account/{id}`, `GET /account/customer/{id}`, `POST /account/`, `PUT /account/`, `PUT /account/withdraw/{id}/{amount}`, `DELETE /account/{id}` |
| products | `GET /product/`, `GET /product/{id}`, `POST /product/`, `PUT /product/`, `DELETE /product/{id}` |
| orders | `GET /order/`, `GET /order/{id}`, `POST /order/` (`{customerId, productIds}`), `PUT /order/{id}` (accept) |

### Errors

`apiErrorInterceptor` turns every failed call into an `ApiError` with the same fields, whatever
caused it: an RFC 9457 problem from a service, an error in the gateway's own format, the Nginx
"gateway down" answer, or a network failure. Components show `title` + `detail`:

| Status | Headline | Detail shown |
|---|---|---|
| 400 | Invalid input | the field errors (`errors`), also attached to the matching form fields |
| 404 | Not found | the backend detail, e.g. "Order 9 not found" |
| 409 | Action not allowed | the backend detail, e.g. "Customer 1 still has 3 account(s): delete them first", "Order 5 cannot be accepted: its status is DONE" |
| 422 | Invalid customer or product | e.g. "Unknown product ids: [99]" |
| 503 / 502 / 0 | Service unavailable / Server unreachable | backend detail, or an explanation that a dependency is down |
| 504 | The server took too long to answer | – |

Lists and pages show an error state with **Try again**. Actions show a toast. Forms show the
message inline.

## 3. Architecture and project structure

```
frontend/
├── Dockerfile, nginx/default.conf.template   production image (§7)
├── proxy.conf.json                           ng serve: /api -> localhost:8080
├── playwright.config.ts, e2e/                end-to-end tests (§6)
└── src/
    ├── environments/                         apiBaseUrl, display currency
    ├── styles.scss, tailwind.css             Material theme + design-system classes, Tailwind
    ├── testing/test-providers.ts             shared unit-test setup (HTTP testing, fakes)
    └── app/
        ├── app.config.ts, app.routes.ts      providers, lazy routes
        ├── core/
        │   ├── api/        CustomerApi, AccountApi, ProductApi, OrderApi, GatewayHealth
        │   ├── http/       ApiError + apiErrorInterceptor
        │   ├── models/     typed interfaces mirroring the backend JSON
        │   ├── notify/     toasts (snack bar)
        │   └── config/     API_BASE_URL token, page-title strategy
        ├── layout/         shell: sidebar, top bar, gateway status
        ├── shared/
        │   ├── components/ page header + breadcrumbs, stat card, status badges, empty/error
        │   │               states, skeleton, confirm dialog, form error messages
        │   ├── pipes/      money
        │   └── utils/      order lines, status presentation, table wiring, validators, search
        └── features/       one folder per area, every route lazy-loaded
            ├── dashboard/
            ├── customers/  list, detail, form dialog
            ├── accounts/   list, detail, form dialog, withdraw dialog
            ├── products/   list, detail, form dialog
            └── orders/     list, detail, create page, accept service
```

Design decisions:

- **One API service per backend resource**, typed with the backend's JSON shapes. Components
  never build URLs.
- **`rxResource` for reads**: loading, error and value come as signals, `reload()` after a change,
  and the previous value stays visible while it reloads. Related data is loaded in separate
  resources, so one service being down hides only the part that depends on it. Example: the
  dashboard still shows customers when product-service is down.
- **Lists**: `MatTable` with sort and pagination. Search and filters are computed signals over
  the loaded list. The backend list endpoints are not paginated, so the pages are computed in the
  browser.
- **Every route is lazy-loaded.** The initial bundle is about 150 kB compressed. Hashed assets
  are cached for one year, and `index.html` is never cached.
- **Design system**: Material components themed through `mat.theme` and token overrides. A few
  global classes (`card`, `badge-*`, `notice`, `skeleton`) are used throughout. Tailwind is used
  for layout. Tailwind's preflight is left out so it does not change Material's styles.
- **Accessibility**: skip link, landmarks, `aria-current` on navigation and breadcrumbs,
  keyboard-operable rows (Enter opens), labelled icon buttons, `role="alert"` for errors,
  reduced-motion support for skeletons, and status shown with an icon and a label, not by
  colour alone.

## 4. Features and business rules

| Area | What you can do |
|---|---|
| Dashboard | Counts of customers, accounts, products and orders; total balance; revenue (sum of DONE order prices); value awaiting payment; rejection rate; status distribution; recent orders; top customers by amount paid. All are computed from the list endpoints (there is no aggregate endpoint) |
| Customers | Search, filter by type, sort, paginate; create and edit (name, type); detail with accounts (`withAccounts`), orders and paid total; open an account for the customer; delete |
| Accounts | List with owner names and balance totals; create and edit (number, balance, owner chosen from the real customer list); detail with the orders paid from it; **withdraw**; delete |
| Products | Search, sort, paginate; create, edit, delete; detail with the orders that contain it |
| Orders | Filter by status (with counts) and customer, search, sort; **create** (customer + product lines with quantities); **detail** with status timeline, lines, price, paying account; **accept** |

Rules the UI respects (the backend still enforces each of them):

- **Prices and discounts come from order-service.** The create page shows the subtotal at
  current catalog prices and the customer-type discount for information only, and says that the
  final price is computed by the server. The client sends only `customerId` and `productIds`,
  with an id repeated once per unit. On an order page, "Discount applied" is the catalog value
  minus the charged price. It is labelled "for reference", because catalog prices may have
  changed since the order was created.
- **The paying account is chosen by order-service.** The create page lists the customer's
  balances. After creation, the account returned by the server is shown.
- **Accept** is offered only for `ACCEPTED` orders. It asks for confirmation with the amount,
  then calls `PUT /order/{id}` and **always re-reads the order** from the server. A refusal is
  shown as the server sent it, for example "its status is DONE" (accepted twice) or "not enough
  funds". The button is disabled while a request is in progress, so a double click sends one
  request.
- **PROCESSING** shows the operator note (payment outcome unknown, see testing.md §4).
  **REJECTED** orders are final. Their page explains why and offers to create a new order for
  the same customer.
- **Withdrawals**: the amount must be a positive whole number no greater than the displayed
  balance. A confirmation dialog shows the amount. A 409 from the server (the balance changed in
  the meantime) is explained as "Insufficient balance". The balance is re-read after a
  withdrawal.
- **Customers with accounts cannot be deleted.** The Delete button is disabled with an
  explanation. If the server still refuses (409), its message is shown and the list reloads.
- Form validation matches the backend: required and non-blank names of at most 255 characters,
  amounts that are whole numbers ≥ 0, unique account numbers (a server 409 is shown on the
  field), and a quantity of 1–100 per line.

Amounts are integers in the backend, with no currency. The UI formats them as `$50,000`.
Change `currencyCode` / `locale` in `environment.ts` to display another currency.

## 5. Running it

**With the whole stack (recommended):**

```bash
docker compose up --build -d        # from the repository root
# open http://localhost:4200        (FRONTEND_HOST_PORT in .env changes the port)
```

**Development server** (hot reload; the backend must be running, gateway on `localhost:8080`):

```bash
cd frontend
npm ci
npm start                           # http://localhost:4200, /api proxied to localhost:8080
```

Do not run both at once on the same port: stop the container first (`docker compose stop frontend`)
or start the dev server with `npx ng serve --port 4300`.

## 6. Tests

| Suite | Command | What it covers |
|---|---|---|
| Unit / component (63 tests) | `cd frontend && npm test` | error mapping of every status, the interceptor, exact URLs and bodies of every API call, order-line and validator helpers; withdraw dialog (invalid amounts never sent, confirmation, 409); order creation (prefill, validation, `productIds` with repeats, ACCEPTED / REJECTED / 422); order detail (accept only when ACCEPTED, confirmation, re-read after success, 409 on a second acceptance, 404 page); order list (skeleton, empty, 503 error, filters); customer deletion (blocked with accounts, 409 explained); dashboard figures with one service down; shared components |
| End-to-end (real browser, real stack) | `cd frontend && npm run e2e:docker` | runs Playwright in the official `mcr.microsoft.com/playwright` image against `http://localhost:4200`. A `setup` project first signs in through the login page with `APP_ADMIN_*` (and `APP_VIEWER_*` if set) from `../.env`, mounted read-only, and saves the session in `frontend/.auth/` (git-ignored) for the other tests. Covers: login redirect with `returnUrl`, field errors, wrong password, HttpOnly `SESSION` cookie, sign-out ending the gateway session (401 afterwards), read-only user without write actions; dashboard against API counts with no console errors (desktop + Pixel 7); deep links, 404 page, unknown order; product create/validate/search/edit/delete; customer create, account opening, duplicate number (409), delete refused, withdrawal with confirmation, client-side refusal of invalid amounts, server-side insufficient balance (409); order created from the form (prefill, validation, `[p,p]` for quantity 2, price 1800 = VIP 10 % from the server, paying account), accept (balance −1800), **repeated acceptance → 409, money withdrawn once**, REJECTED order (no accept, `PUT` → 409), 422 / 400 problem bodies |
| Outage scenarios | `docker compose stop account-service` then `OUTAGE=account-service npm run e2e:docker -- outage`; `docker compose stop gateway-service` then `OUTAGE=gateway npm run e2e:docker -- outage` (start the containers again afterwards) | the customer page still shows the customer with a "Service unavailable" panel; the account list shows the error; order creation answers 503; with the gateway stopped, the UI still loads, the session cannot be confirmed so the console shows the login page, and signing in explains that the API gateway is not reachable |

The end-to-end tests create their own data (names end with a per-run suffix) and delete what the
API allows. Orders cannot be deleted (there is no endpoint), so each run leaves its orders, whose
customer is shown as "Customer #N".

`npm run e2e` runs Playwright directly if Chromium is installed locally (`npx playwright install chromium`).

## 7. Docker integration

- `frontend/Dockerfile`, **multi-stage**: `node:22-alpine` runs `npm ci` and
  `ng build --configuration production`, then `nginxinc/nginx-unprivileged:1.29-alpine` (runs as
  uid 101, port 8080) serves `dist/frontend/browser`. The final image contains no Node.js.
- `frontend/nginx/default.conf.template` is rendered by the image's entrypoint (`envsubst`).
  It provides:
  - SPA fallback (`try_files … /index.html`) so deep links such as `/orders/12` work;
  - `location ^~ /api/` → `proxy_pass http://${GATEWAY_UPSTREAM}` with the prefix removed. The
    name is resolved **per request** through Docker's DNS (`resolver 127.0.0.11`), so Nginx starts
    even if the gateway is down and follows the gateway when its container is recreated;
  - if the gateway is unreachable, a `503 application/problem+json` body, shown in the UI as
    "The API gateway is not reachable";
  - gzip, `Cache-Control` (hashed assets cached for 1 year, `index.html` `no-cache`), and
    security headers (CSP `default-src 'self'`, `X-Frame-Options DENY`, `nosniff`,
    `Referrer-Policy`). Critical-CSS inlining is turned off in `angular.json` because it needs
    an inline script, which the CSP blocks;
  - `/healthz` for the health check.
- `docker-compose.yml`, service `frontend`: built from `./frontend`, published on
  `${FRONTEND_HOST_PORT:-4200}`, on its own network `frontend-net` shared **only with the
  gateway** (the gateway is now on `consul-net` + `frontend-net`). `depends_on` the gateway
  being healthy, has its own health check, `restart: unless-stopped`, `cap_drop: ALL`,
  `no-new-privileges`, and `mem_limit: 64m` (about 15 MB used).

## 8. Limitations

- **No "reject order" action.** The backend has no endpoint for it. An order is `REJECTED` only
  when it is created and no account can pay. The UI shows that outcome but cannot reject an
  `ACCEPTED` order.
- **No server-side pagination or aggregates.** The list endpoints return every row, so search,
  pages and dashboard figures are computed in the browser. This is fine for this demo's volumes.
  Large data sets would need paged endpoints.
- **Discount preview is informative.** The loyalty cap is a server setting
  (`order.discount.max-loyalty-percent`), so the create page does not compute a final price.
- **Account creation does not check that the customer exists** (account-service has no such
  check). The UI only offers existing customers.
- **Two fixed users** (admin and an optional read-only viewer) from `.env`, checked by the
  gateway; no user management or password change in the UI ([security.md](security.md)).
- **During an account-service outage**, `GET /account/` through the gateway can briefly answer
  500 before 503 (gateway behaviour, see testing.md §4). The UI shows "Unexpected server error"
  in that case.
