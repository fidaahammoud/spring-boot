# Security: login, roles and CSRF

This document explains **who may use the system and how that is checked**: the login of the web
console, HTTP Basic for API clients, the two roles, CSRF protection, brute-force protection, and
the limits of this design. Everything is enforced at **one place, the API gateway**
(`gateway-service`, package `pl.piomin.services.gateway.security`).

Related documents: [gateway.md](gateway.md) (how requests are routed), [frontend.md](frontend.md)
(the web console), [installation.md](installation.md) (setup), [testing.md](testing.md).

> **How this document was verified.** The responses below were checked against the running Docker
> Compose stack (December 2026) with `curl`, and are covered by `GatewaySecurityTest` (gateway unit
> tests), the security section of `scripts/e2e_api_test.py` and the Playwright tests
> `frontend/e2e/auth.setup.ts` / `auth.e2e.ts`. Points that no test covers are marked as such.

---

## 1. Overview

```mermaid
flowchart LR
    browser([Browser<br/>web console]) -- "SESSION cookie<br/>+ X-XSRF-TOKEN on writes" --> nginx["frontend (Nginx)<br/>:4200 /api/*"]
    nginx --> gw
    cli([curl / scripts]) -- "Authorization: Basic …" --> gw["gateway-service :8080<br/>Spring Security<br/>login · roles · CSRF · lockout"]
    gw -- "Cookie and Authorization<br/>removed" --> svc["account / customer /<br/>product / order services"]
```

- There are **two kinds of clients**, both checked by the gateway with the same users:
  - the **web console** signs in once (`POST /auth/login`) and then uses a **server-side session**;
  - **API clients** (curl, scripts) send **HTTP Basic** credentials with every request (stateless).
- There are **two roles**: `ADMIN` (read and write) and `VIEWER` (read only).
- The **business services have no security of their own**. They are protected because they are
  not reachable from outside Docker except through the gateway (§8).

---

## 2. Configuration

The users are set in `.env` and passed to the gateway by `docker-compose.yml`
(`app.security.*` in `gateway-service/src/main/resources/application.yml`):

| `.env` variable | Default | Meaning |
|---|---|---|
| `APP_ADMIN_USERNAME` | `admin` | Administrator user name |
| `APP_ADMIN_PASSWORD` | **none, required** | Administrator password. `docker compose` refuses to start without it (`set APP_ADMIN_PASSWORD in .env`), and the gateway itself refuses to start if it is empty |
| `APP_VIEWER_USERNAME` | empty | Read-only user name (optional) |
| `APP_VIEWER_PASSWORD` | empty | Read-only password. The viewer exists only when **both** viewer variables are set |
| `SESSION_COOKIE_SECURE` | `false` | `true` when the site is served over HTTPS: the cookies are then sent only over HTTPS |

Fixed settings in `application.yml`:

| Property | Value | Meaning |
|---|---|---|
| `app.security.max-failed-attempts` | `5` | Failed logins for one user name before it is locked |
| `app.security.lock-duration` | `1m` | How long it stays locked |
| `server.reactive.session.timeout` | `30m` | The session ends after 30 minutes without requests |

**Choosing a password**: for example `openssl rand -base64 24`. The gateway hashes plain-text
passwords with BCrypt when it starts, so they are not kept in memory as plain text. A value that
starts with `{` is taken as already encoded (for example `{bcrypt}$2a$10$…`, in single quotes in
`.env` because of the `$` signs). *Not covered by tests*, and the e2e tests need the plain
password in `.env`, so keep plain text in a development setup.

After changing a value: `docker compose up -d gateway-service` (the users are read at startup;
existing sessions are lost, see §10).

---

## 3. Roles and permissions

| Request | Anonymous | `VIEWER` | `ADMIN` |
|---|---|---|---|
| `GET /actuator/health` (and `/actuator/health/**`) | ✅ | ✅ | ✅ |
| `GET /account/**`, `/customer/**`, `/product/**`, `/order/**` | 401 | ✅ | ✅ |
| `POST`, `PUT`, `DELETE` on those paths | 403 (CSRF) / 401 | **403** | ✅ |
| `GET /auth/me` | 401 | ✅ | ✅ |
| `POST /auth/login`, `POST /auth/logout` | ✅ (CSRF token needed) | ✅ | ✅ |
| any other path (e.g. `/actuator/info`, unknown routes) | 401 | 404 | 404 |

The rules are in `SecurityConfig.securityWebFilterChain`: health is public, `GET` on the four API
prefixes needs `ADMIN` or `VIEWER`, everything else on them needs `ADMIN`, and any other path needs
a login.

The web console follows the same rules: a viewer sees no create/edit/delete buttons
(`*appIfAdmin` directive) and pages that only change data, such as *New order*, send them back to
the dashboard (`adminGuard`). This is only for convenience: **the gateway is what enforces the
rules**, the UI could not prevent a direct request.

---

## 4. Web console: session login

### 4.1 Sequence

```mermaid
sequenceDiagram
    participant B as Browser (Angular)
    participant G as Gateway
    B->>G: GET /auth/me
    G-->>B: 401 + Set-Cookie XSRF-TOKEN (readable by JS)
    B->>G: POST /auth/login (form: username, password)<br/>X-XSRF-TOKEN header
    G-->>B: 200 {"username":"admin","roles":["ADMIN"]}<br/>Set-Cookie SESSION (HttpOnly), new session id
    B->>G: GET /api/product/ (Cookie: SESSION)
    G-->>B: 200
    B->>G: POST /api/product/ (Cookie: SESSION, X-XSRF-TOKEN)
    G-->>B: 200
    B->>G: POST /auth/logout (X-XSRF-TOKEN)
    G-->>B: 204, session invalidated
```

The browser calls everything through Nginx on the same origin (`/api/...` → gateway), so no CORS
is needed and none is enabled.

### 4.2 Cookies

| Cookie | Attributes | Content | Why |
|---|---|---|---|
| `SESSION` | `HttpOnly`, `SameSite=Strict`, `Path=/`, `Secure` if `SESSION_COOKIE_SECURE=true` | Random session id; the user is stored **in the gateway's memory** | JavaScript cannot read it, so an XSS bug could not steal it; `Strict` keeps other sites from sending it |
| `XSRF-TOKEN` | **not** HttpOnly, `SameSite=Strict`, `Path=/` | CSRF token | Angular must read it to copy it into the `X-XSRF-TOKEN` header |

No token or password is kept in `localStorage`/`sessionStorage`. The app learns who is logged in by
asking `GET /auth/me`.

After a successful login the gateway **changes the session id**, so an id planted before the login
(session fixation) cannot be used.

### 4.3 CSRF protection

Every request that is not `GET`/`HEAD`/`OPTIONS`/`TRACE` (including `/auth/login` and
`/auth/logout`) must carry the `XSRF-TOKEN` cookie value in the `X-XSRF-TOKEN` header
(double-submit cookie). Angular's `HttpClient` does this automatically for same-origin URLs. A
page on another site can neither read the cookie nor set the header.

The CSRF check runs **before** the role check. So a write without session, without Basic
credentials and without a token is answered `403 Missing or invalid CSRF token`, not `401`
(`GatewaySecurityTest`, `scripts/e2e_api_test.py` "anonymous write").

### 4.4 End of session

- **Sign out** (user menu) calls `POST /auth/logout`: the session is deleted on the gateway.
  Afterwards `GET /auth/me` answers 401 (tested in `auth.e2e.ts`).
- **Timeout**: 30 minutes without requests.
- **Gateway restart**: sessions are in memory, so everybody must sign in again.

When an API call answers 401 (session ended), the console's `authInterceptor` sends the user to
the login page with `?returnUrl=`, and back to the same page after signing in. The return URL is
accepted only if it is a path of the app itself (no `//host` or external URL).

---

## 5. API clients: HTTP Basic

Scripts and `curl` send the user with every request. Nothing is stored on the gateway (no session
cookie is created), and **no CSRF token is needed** with Basic credentials:

```bash
set -a; . ./.env; set +a            # load APP_ADMIN_PASSWORD (and the others) into the shell
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/product/1
curl -u "admin:$APP_ADMIN_PASSWORD" -X POST localhost:8080/product/ \
     -H 'Content-Type: application/json' -d '{"name":"Laptop","price":5000}'
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/auth/me     # {"username":"admin","roles":["ADMIN"]}
```

Skipping CSRF for Basic is safe here because:

- a browser sends Basic credentials by itself only after a `WWW-Authenticate` challenge, and the
  gateway **never sends one** (its 401 answers have no such header, so browsers also never show
  their own login pop-up);
- a page on another site cannot add an `Authorization` header to a cross-site request without CORS,
  which is not enabled.

---

## 6. Responses

All security errors are RFC 9457 problem details (`Content-Type: application/problem+json`), like
the business errors of the services ([testing.md](testing.md)). Verified on the live stack:

| Situation | Status | `detail` |
|---|---|---|
| No session and no Basic credentials (read) | 401 | `Authentication required: log in first` |
| Wrong Basic credentials, or a Basic user that is locked | 401 | `Authentication required: log in first` |
| Wrong user name or password at `POST /auth/login` | 401 | `Invalid username or password` |
| Too many failures at `POST /auth/login` | 401 | `Too many failed logins: try again in N s` |
| Write without (valid) CSRF token | 403 | `Missing or invalid CSRF token: reload the page and try again` |
| `VIEWER` sends a write | 403 | `Your account is read-only: this action needs the ADMIN role` |
| Login OK | 200 | body `{"username":"…","roles":["ADMIN"]}` (JSON, not a problem) |
| Logout | 204 | no body |

The messages never say whether the user name exists.

---

## 7. Brute-force protection

`LoginAttemptGuard` counts failed logins **per user name** (trimmed and case-insensitive), for the
login form and for Basic credentials. After 5 failures the name is locked for 1 minute: during that
time even the correct password is refused. A successful login resets the counter. Locks are logged
by the gateway:

```
WARN … LoginAttemptGuard : Login locked for user 'admin' until 2026-12-21T18:41:41Z after 5 failed attempts
```

Basic clients get the generic 401 while locked; the login form shows the "try again in N s"
message. Counters are kept in memory, per gateway instance, and are reset by a restart.

---

## 8. What reaches the business services

- The gateway **removes the `Cookie` and `Authorization` headers** from every forwarded request
  (`default-filters: RemoveRequestHeader=…` in `application.yml`), so session ids, CSRF tokens and
  passwords stop at the gateway and never appear in the services' logs. *This is configuration,
  not covered by an automated test.*
- The services trust every request they receive. They are not published on the host: from outside
  Docker they can only be reached through the gateway. Inside Docker, the frontend's Nginx can
  reach only the gateway (network `frontend-net`); the databases are on private networks the
  gateway is not part of ([gateway.md](gateway.md) §5.2, [architecture.md](architecture.md)).
- Calls **between** services (OpenFeign, e.g. order-service → account-service) do not pass through
  the gateway and are not authenticated.

The services do not know who the user is: there is no per-user data and no user header is
forwarded.

---

## 9. Tests

| Test | What it checks |
|---|---|
| `GatewaySecurityTest` (`cd gateway-service && mvn test`) | 401 without a `WWW-Authenticate` header; Basic for API clients without CSRF; viewer may read but not write; session login with CSRF, HttpOnly/SameSite cookies, new session id, logout; lockout after repeated failures |
| `scripts/e2e_api_test.py` (section "security") | the same rules on the live stack: anonymous, wrong credentials, health public, `/auth/me`, viewer read/write/delete, login and CSRF through cookies |
| `frontend/e2e/auth.setup.ts`, `auth.e2e.ts` (`npm run e2e:docker`) | signing in through the real login page, redirect with `returnUrl`, field errors, wrong password, `SESSION` not readable by page scripts, sign-out ends the gateway session, viewer sees no write actions |
| `frontend/src/app/core/auth/auth.spec.ts` (`npm test`) | `AuthService`, guards, 401 interceptor and the login page (errors, safe `returnUrl`) |

The Playwright tests and the e2e script read the users from `.env`; the Playwright login uses the
real page, then the other tests reuse the saved session (`frontend/.auth/`, git-ignored).

---

## 10. Limitations

This is a reasonable setup for a development or demo installation. Points to address before real
use:

| Limitation | Effect | What to do |
|---|---|---|
| **Plain HTTP** | Basic credentials and the session cookie travel unencrypted | Put the stack behind TLS (reverse proxy or Netty SSL) and set `SESSION_COOKIE_SECURE=true` |
| **Sessions and lock counters in memory** | Lost on gateway restart; would not work with several gateway instances | Spring Session with Redis (or a database) |
| **Lockout by user name** | Anyone can lock out `admin` for a minute by sending 5 wrong passwords | Add per-IP rate limiting (e.g. `RequestRateLimiter`) in front of the login |
| **Two fixed users from `.env`** | No user management, no password change from the UI | An identity provider (OAuth2 / OpenID Connect, e.g. Keycloak); the gateway as OAuth2 client / resource server |
| **Services trust the network** | Anything that gets into the Docker networks can call them directly | Service-to-service authentication (mTLS, or JWTs forwarded by the gateway and checked by each service) |
| **No per-user data rules** | Every logged-in user sees all customers, accounts and orders | Business-level checks in each service, based on a forwarded identity |
| **No audit log** | Only logins (success, failure, lock) are logged, not who changed what | Log the user name per write at the gateway |

---

## 11. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `docker compose up` fails with `set APP_ADMIN_PASSWORD in .env` | Set `APP_ADMIN_PASSWORD` in `.env` |
| Every `curl` answers 401 | Add `-u "admin:$APP_ADMIN_PASSWORD"`, after `set -a; . ./.env; set +a` |
| 403 `Missing or invalid CSRF token` from a script | The script sends cookies but no `X-XSRF-TOKEN` header: use Basic credentials instead, or copy the `XSRF-TOKEN` cookie value into the header |
| 403 in the browser after a long pause | The page has an outdated token: reload it |
| `Too many failed logins` | Wait for the time shown (1 minute), or restart the gateway |
| Everyone was logged out | The gateway restarted (sessions are in memory) or 30 minutes passed |
| The viewer cannot sign in | `APP_VIEWER_USERNAME` **and** `APP_VIEWER_PASSWORD` must both be set; then `docker compose up -d gateway-service` |
