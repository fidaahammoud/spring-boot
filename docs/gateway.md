# The API Gateway (`gateway-service`)

This document explains **how the API gateway of this project works**, based on its actual
source code, configuration and tested behaviour. It is written for readers who are new to
API gateways.

Related documents: [architecture.md](architecture.md) (the whole system) and
[installation.md](installation.md) (how to run it).

> **How this document was verified.** Every route, filter, header and error response below was
> checked against the running Docker Compose stack (December 2026), including the gateway's own
> actuator view of its routes and filters. Statements marked **Not implemented** describe features
> that this project does not have.

---

## 1. Introduction

### 1.1 What is an API gateway?

An **API gateway** is a server that sits in front of a group of backend services and acts as their
**single front door**. Clients do not talk to each service directly; they send every request to
the gateway, which decides which service should handle it, forwards the request, and passes the
answer back.

A simple analogy: the gateway is a hotel reception desk. Guests (clients) always go to the desk,
and the desk sends each request to the right department (service). Guests don't need to know
where each department is.

### 1.2 Why this project uses one

This project has four business microservices (account, customer, product, order). Each one
listens on port 8080 **inside its own container**, and their addresses can change every time a
container is recreated. Without a gateway, a client would need to know all four addresses.

With the gateway:

- Clients use **one address**: `http://localhost:8080`.
- The first part of the URL path chooses the service: `/account/…`, `/customer/…`, `/product/…`, `/order/…`.
- The gateway looks up the current address of the service in **Consul** (the service registry),
  so nothing is hard-coded.

### 1.3 Problems it solves here

| Problem | How the gateway solves it in this project |
|---|---|
| Many services, many addresses | One public entry point; only the gateway (port 8080) is published on the host |
| Service addresses change | Routes point to service **names** (`lb://account-service`), resolved through Consul at request time |
| Internal services should not be public | The 4 services and their databases are not published; the gateway is the only way in from outside Docker |
| Clients shouldn't depend on internal URL layouts | The gateway removes the routing prefix (`/account/1` → `/1`) so each service keeps its own simple paths |

It is also the **only place where users are checked**: login, roles and CSRF protection (§5,
[security.md](security.md)). What it does **not** do (see §5 and §8): CORS, rate limiting,
retries, circuit breakers or fallbacks (those are in the services that call other services:
[resilience.md](resilience.md)).

---

## 2. API Gateway architecture

### 2.1 Where the gateway sits

```mermaid
flowchart LR
    client([Client<br/>curl / browser / app])
    subgraph docker["Docker Compose project (network consul-net)"]
        gw["gateway-service<br/>Spring Cloud Gateway<br/>container port 8080"]
        consul[("Consul<br/>service registry")]
        acc[account-service]
        cus[customer-service]
        prd[product-service]
        ord[order-service]
        accdb[(account-db)]
        cusdb[(customer-db)]
        prddb[(product-db)]
        orddb[(order-db)]
    end
    client -- "HTTP localhost:8080" --> gw
    gw -- "which instances?" --> consul
    gw -- "/account/**" --> acc
    gw -- "/customer/**" --> cus
    gw -- "/product/**" --> prd
    gw -- "/order/**" --> ord
    acc --> accdb
    cus --> cusdb
    prd --> prddb
    ord --> orddb
    cus -. "Feign (direct, not via gateway)" .-> acc
    ord -. "Feign (direct, not via gateway)" .-> acc & cus & prd
```

Key points:

- **North-south traffic** (client → system) always goes through the gateway.
- **East-west traffic** (service → service) does **not** go through the gateway. For example,
  order-service calls customer-service directly with an OpenFeign client, which also looks up the
  address in Consul.
- The gateway never touches a database. Each PostgreSQL database is on a private network shared
  only with its own service; the gateway is not on those networks and cannot reach them.

### 2.2 Services that communicate through the gateway

| Service | Reached through the gateway at | Database behind it |
|---|---|---|
| account-service | `/account/**` | `account_db` |
| customer-service | `/customer/**` | `customer_db` |
| product-service | `/product/**` | `product_db` |
| order-service | `/order/**` | `order_db` |

Consul is **not** routed through the gateway; its UI is published separately on `localhost:8500`.

### 2.3 Technology

| Item | Value (from `gateway-service/pom.xml` and the running container) |
|---|---|
| Library | Spring Cloud Gateway **server WebFlux** 5.1.0 (`spring-cloud-starter-gateway-server-webflux`) |
| Programming model | Reactive (Spring WebFlux), non-blocking |
| Web server | **Netty** (log: `Netty started on port 8080 (http)`), not Tomcat |
| Service discovery | Spring Cloud Consul Discovery 5.1.0 |
| Load balancing | Spring Cloud LoadBalancer 5.1.0 (comes with Consul Discovery) |
| Configuration | `application.yml` + Consul KV (Spring Cloud Consul Config) + environment variables |
| Monitoring | Spring Boot Actuator (`/actuator/health` only); container metrics, logs and Consul health in the supervision stack ([supervision.md](supervision.md)) |
| Java code | Only `GatewayApplication.java`, a standard `@SpringBootApplication` main class. **All gateway behaviour is configuration**: there are no custom filters, routes or beans in Java |

---

## 3. How the API gateway works: the request lifecycle

This section follows one real request, `GET http://localhost:8080/customer/1`, from the client to
customer-service and back.

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant N as Gateway (Netty, :8080)
    participant R as Route matching
    participant F as Filter chain
    participant LB as LoadBalancer
    participant K as Consul
    participant S as customer-service

    C->>N: GET /customer/1
    N->>R: find a route whose predicate matches
    R-->>N: route "customer-service" (Path=/customer/**)
    N->>F: run route filter + global filters (in order)
    F->>F: RewritePath: /customer/1 → /1
    F->>LB: choose an instance of "customer-service"
    LB->>K: instances of customer-service? (cached list)
    K-->>LB: customer-service:8080
    LB-->>F: http://customer-service:8080/1
    F->>S: GET /1 (Host: customer-service:8080)
    S-->>F: 200 {"name":"John Scott",...}
    F-->>N: response status, headers, body
    N-->>C: 200 {"name":"John Scott",...}
```

Step by step:

1. **The client sends an HTTP request** to `localhost:8080`. Docker forwards host port 8080
   (`GATEWAY_HOST_PORT`) to port 8080 of the `gateway-service` container.
2. **The gateway receives it.** The Netty web server accepts the connection and hands the request
   to Spring Cloud Gateway.
3. **Route matching.** The gateway compares the path with each route's **predicate** (a condition).
   `/customer/1` matches `Path=/customer/**`, so the route `customer-service` is selected. If no
   route matches, the gateway answers `404` itself (§8).
4. **Authentication and authorization.** Spring Security checks the session cookie or the Basic
   credentials, the role (`VIEWER` may only read) and, for writes from the browser, the CSRF
   token. A refused request ends here with 401 or 403 and never reaches a service (§5).
5. **Filters.** The route's own filter, `RewritePath`, changes the path from `/customer/1` to `/1`.
   Then the gateway's built-in **global filters** run (§6): they turn the route's target
   `lb://customer-service` into a concrete URL.
6. **Service discovery and load balancing.** The LoadBalancer asks Consul (through a cached list)
   for instances of `customer-service` and picks one: `customer-service:8080`. Docker DNS resolves
   that name to the container's IP on `consul-net`.
7. **Forwarding.** The gateway's HTTP client sends `GET /1` to customer-service. The client's
   headers are passed on, and the `Host` header becomes `customer-service:8080`.
8. **Receiving the response.** customer-service reads customer 1 from `customer_db` and answers
   `200` with JSON.
9. **Returning the response.** The gateway copies the status, headers and body back to the client
   unchanged.

What the backend actually receives, captured in customer-service's request log
(`CommonsRequestLoggingFilter`) for `curl -H 'X-Demo: hello' localhost:8080/customer/1`:

```
REQ:GET /1, headers=[User-Agent:"curl/8.18.0", Accept:"*/*", X-Demo:"hello", host:"customer-service:8080"]
```

So the gateway removed the `/customer` prefix, kept the client's headers and replaced `Host`.
It did **not** add `X-Forwarded-For` / `X-Forwarded-Host` / `Forwarded` headers: Spring Cloud
Gateway only adds them when trusted proxies are configured
(`spring.cloud.gateway.server.webflux.trusted-proxies`), and this project does not configure that.
The backend therefore doesn't know the original client IP or the `/customer` prefix.

---

## 4. Routing configuration

### 4.1 How routes are defined

Routes are defined **declaratively** in `gateway-service/src/main/resources/application.yml`
under the Spring Cloud Gateway 5.x prefix `spring.cloud.gateway.server.webflux`. A route has:

- an **`id`**: a name for the route;
- a **`uri`**: where matching requests go. `lb://<name>` means "a service named `<name>`, found
  through service discovery and load-balanced", not a fixed address;
- **`predicates`**: conditions a request must meet; here, only `Path`;
- **`filters`**: changes applied to the request or response; here, only `RewritePath`.

The actual configuration (shown in full):

```yaml
spring:
  application:
    name: gateway-service
  cloud:
    gateway:
      server:
        webflux:   # Spring Cloud Gateway 5.x property prefix (was spring.cloud.gateway.*)
          discovery:
            locator:
              enabled: false
          routes:
            - id: account-service
              uri: lb://account-service
              predicates:
                - Path=/account/**
              filters:
                - RewritePath=/account/(?<path>.*), /$\{path}
            - id: customer-service
              uri: lb://customer-service
              predicates:
                - Path=/customer/**
              filters:
                - RewritePath=/customer/(?<path>.*), /$\{path}
            - id: order-service
              uri: lb://order-service
              predicates:
                - Path=/order/**
              filters:
                - RewritePath=/order/(?<path>.*), /$\{path}
            - id: product-service
              uri: lb://product-service
              predicates:
                - Path=/product/**
              filters:
                - RewritePath=/product/(?<path>.*), /$\{path}
```

Notes on the syntax:

- `/account/**` matches `/account` and anything below it (`/account/1`, `/account/customer/1`, …).
  The gateway reports these predicates as `Paths: [/account/**], match trailing slash: true`.
- `(?<path>.*)` is a regular expression with a **named group** called `path` that captures
  everything after `/account/`. `/${path}` puts it back after a single `/`.
- In YAML it is written `$\{path}` (with a backslash) so that Spring does not mistake `${path}` for
  one of its own property placeholders.
- All 4 service routes have the default order `0`; their prefixes don't overlap, so the order doesn't matter.
- A fifth route, `block-actuator-prometheus` (order `-1`, so it is evaluated first), matches
  `/*/actuator/prometheus` and answers `404` without forwarding (`uri: no://op`, filter
  `SetStatus=404`). It exists because the data services expose Prometheus metrics on their internal
  port for the supervision stack ([supervision.md](supervision.md) §5.6); without it,
  `/account/actuator/prometheus` would be rewritten and forwarded, making them public.

### 4.2 The routes and their destinations

| Route id | Matches | Rewrites to | Destination (Consul service name) |
|---|---|---|---|
| `account-service` | `/account/**` | `/account/<rest>` → `/<rest>` | account-service, container port 8080 |
| `customer-service` | `/customer/**` | `/customer/<rest>` → `/<rest>` | customer-service, container port 8080 |
| `order-service` | `/order/**` | `/order/<rest>` → `/<rest>` | order-service, container port 8080 |
| `product-service` | `/product/**` | `/product/<rest>` → `/<rest>` | product-service, container port 8080 |
| `block-actuator-prometheus` | `/*/actuator/prometheus` | – (not forwarded) | none: `404` from the gateway |

### 4.3 Real endpoint mapping

Every endpoint the four services implement (from their `@RestController` classes), with the URL
to use through the gateway:

| Gateway URL (client) | Forwarded as | Service | What it does |
|---|---|---|---|
| `GET /account/` | `GET /` | account | every account, by id |
| `GET /account/{id}` | `GET /{id}` | account | one account |
| `GET /account/customer/{customerId}` | `GET /customer/{customerId}` | account | accounts of a customer |
| `POST /account/ids` (body `[1,2]`) | `POST /ids` | account | accounts by ids |
| `POST /account/` | `POST /` | account | create an account |
| `PUT /account/` | `PUT /` | account | update an account |
| `PUT /account/withdraw/{id}/{amount}` | `PUT /withdraw/{id}/{amount}` | account | withdraw money |
| `DELETE /account/{id}` | `DELETE /{id}` | account | delete an account |
| `GET /customer/` | `GET /` | customer | every customer, by id (without accounts) |
| `GET /customer/{id}` | `GET /{id}` | customer | one customer |
| `GET /customer/withAccounts/{id}` | `GET /withAccounts/{id}` | customer | customer + accounts (customer-service calls account-service) |
| `POST /customer/ids` | `POST /ids` | customer | customers by ids |
| `POST /customer/`, `PUT /customer/`, `DELETE /customer/{id}` | `POST /`, `PUT /`, `DELETE /{id}` | customer | create / update / delete |
| `GET /product/` | `GET /` | product | every product, by id |
| `GET /product/{id}` | `GET /{id}` | product | one product |
| `POST /product/ids` | `POST /ids` | product | products by ids |
| `POST /product/`, `PUT /product/`, `DELETE /product/{id}` | `POST /`, `PUT /`, `DELETE /{id}` | product | create / update / delete |
| `POST /order/` | `POST /` | order | create (price) an order |
| `GET /order/` | `GET /` | order | every order, newest first |
| `GET /order/{id}` | `GET /{id}` | order | one order |
| `PUT /order/{id}` | `PUT /{id}` | order | accept an order (withdraws money) |

The web frontend ([frontend.md](frontend.md)) calls exactly these URLs, prefixed with `/api`
on its own origin: its Nginx removes the prefix and forwards to `gateway-service:8080` over
`frontend-net`, so browsers never need CORS.

### 4.4 Paths that behave unexpectedly

| Request | What happens | Why |
|---|---|---|
| `PUT /account` (no trailing slash) | `405 Method Not Allowed` from account-service | The route matches, but `RewritePath` needs `/account/` followed by something, so the path stays `/account`. account-service has no `PUT /account` endpoint. **Use `PUT /account/`** |
| `GET /account` | `400 Bad Request` from account-service | Same reason: `/account` reaches the service unchanged and matches `GET /{id}` with `id = "account"`, which is not a number |
| `GET /account-service/1` | `404 Not Found` from the gateway | Service-name URLs are not routed (the discovery locator is disabled, §10) |
| `GET /` or `GET /unknown/1` | `404 Not Found` from the gateway | No route matches |
| `GET /actuator/health` | `200 {"status":"UP",…}` from the **gateway itself** | Not routed: it is the gateway's own Actuator endpoint |
| `GET /account/actuator/health` | `200` from account-service | Forwarded like any other path (unchanged behaviour) |
| `GET /account/actuator/prometheus` (any service prefix) | `404` from the gateway | Blocked by the `block-actuator-prometheus` route (§4.2) |
| `GET /actuator/prometheus` | `404` | The gateway exposes only `health` (`MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health`) |

---

## 5. Security

The full description is in **[security.md](security.md)**. In short:

### 5.1 What is implemented

| Feature | Status | Where |
|---|---|---|
| Authentication | ✅ web console: `POST /auth/login` + server-side session (`SESSION` cookie, HttpOnly, SameSite=Strict); API clients: HTTP Basic on every request | `security/SecurityConfig.java` |
| Authorization | ✅ `ADMIN` = read and write, `VIEWER` = `GET` only; `/actuator/health` public; everything else needs a login | same |
| CSRF protection | ✅ for session requests (cookie `XSRF-TOKEN` → header `X-XSRF-TOKEN`); not needed with Basic | same |
| Brute-force protection | ✅ 5 failed logins per user name → locked for 1 minute | `security/LoginAttemptGuard.java` |
| Credentials kept from the services | ✅ `Cookie` and `Authorization` removed from forwarded requests | `default-filters` in `application.yml` |
| JWT / OAuth2 / OpenID Connect, API keys | ❌ not implemented | users come from `.env` (`APP_ADMIN_*`, `APP_VIEWER_*`) |
| CORS | ❌ not configured (on purpose) | the web console calls the API on its own origin through Nginx; browser apps from another origin are blocked |
| Rate limiting | ❌ none | no `RequestRateLimiter` filter, no Redis |
| HTTPS / TLS | ❌ plain HTTP | Netty listens on `http` port 8080; set `SESSION_COOKIE_SECURE=true` behind a TLS proxy |

Security errors are RFC 9457 problems, like the services' errors: `401` (not logged in, bad or
locked credentials) and `403` (read-only user, missing CSRF token). The 401 answers carry no
`WWW-Authenticate` header, so browsers never show their own login pop-up.

**The microservices have no security of their own**: they trust every request they receive.

### 5.2 What protects the services

The protection of the services is **network isolation**:

- Only the gateway (`8080`) and Consul (`8500`) are published on the host among the application
  components (the supervision stack adds Grafana `3000` with login, Prometheus on `127.0.0.1:9090`
  and Node Exporter `9100`, see [supervision.md](supervision.md) §12). The four services and the
  four databases have no host port, so from outside Docker they can be reached **only through
  the gateway**, which checks the user first.
- The frontend's Nginx shares only the network `frontend-net` with the gateway: it cannot reach a
  service directly.
- Databases sit on private Docker networks that the gateway is not part of.
- Consul runs with ACLs (`default_policy = deny`). The gateway uses the limited `CONSUL_APP_TOKEN`
  (from `.env`) to register itself and read the service catalog and its configuration. This
  protects **Consul**, not the business API.

### 5.3 Responsibilities

| Responsibility | Gateway | Microservices | Today |
|---|---|---|---|
| Single entry point, hiding internal services | ✅ | – | implemented (only gateway published) |
| Verifying identity (login) | ✅ | – | implemented: session or HTTP Basic |
| Coarse access rules (e.g. "only admins may `DELETE`") | ✅ | – | implemented: `ADMIN` / `VIEWER` |
| Business-level rules (e.g. "a customer may only see own accounts") | – | the owning service | **not implemented** (no user identity is forwarded) |
| Input validation | – | the owning service | implemented (Bean Validation, problem details) |
| Protecting Consul | – | – | Consul ACL tokens |

Possible next steps (suggestions, not part of the project) are listed in
[security.md](security.md) §10: TLS, a shared session store, an identity provider (OAuth2), and
authentication between services.

---

## 6. Filters and middleware

A **filter** is code that runs on every request that passes through the gateway, before it is
forwarded and/or after the response comes back. There are two kinds:

- **Route filters**: configured on one route in `application.yml`.
- **Global filters**: built into Spring Cloud Gateway, applied to every routed request, ordered by
  a number (lower runs first).

### 6.1 Route filter: `RewritePath` (the only configured filter)

| | |
|---|---|
| Configured on | all 4 routes |
| Runs | before the request is forwarded (order 1 within the route) |
| Does | replaces the path using a regular expression |
| Why | the services' controllers are mapped at the root (`/{id}`, `/ids`, `/withdraw/...`); they don't know about the `/account`, `/customer`, … prefixes |

| Client request | Path forwarded to the service |
|---|---|
| `GET /product/1` | `GET /1` |
| `POST /product/ids` | `POST /ids` |
| `PUT /account/withdraw/7/100` | `PUT /withdraw/7/100` |
| `GET /customer/withAccounts/2` | `GET /withAccounts/2` |
| `POST /order/` | `POST /` |
| `PUT /account` | `PUT /account` (unchanged: regex needs `/account/…`) |

### 6.2 Global filters (built in)

The running gateway reports these global filters (read from its `/actuator/gateway/globalfilters`
endpoint, which was exposed temporarily for this document):

```mermaid
flowchart TB
    in([request]) --> a["RemoveCachedBodyFilter<br/>AdaptCachedBodyGlobalFilter"]
    a --> b["NettyWriteResponseFilter<br/>(order -1)"]
    b --> c["GatewayMetricsFilter<br/>ForwardPathFilter<br/>(order 0)"]
    c --> rp["route filter:<br/>RewritePath"]
    rp --> d["RouteToRequestUrlFilter<br/>(10000)"]
    d --> e["ReactiveLoadBalancerClientFilter<br/>(10150)"]
    e --> f["LoadBalancerServiceInstanceCookieFilter<br/>(10151)"]
    f --> g["NettyRoutingFilter<br/>(sends the request)"]
    g --> svc([backend service])
```

| Order | Global filter | What it does in this project |
|---|---|---|
| −2147483648 / −2147482648 | `RemoveCachedBodyFilter`, `AdaptCachedBodyGlobalFilter` | Internal helpers for filters that cache the request body. No configured filter does that here, so they have nothing to do |
| −1 | `NettyWriteResponseFilter` | After the backend answers, writes the backend's response body back to the client |
| 0 | `GatewayMetricsFilter` | Records request timing metrics with Micrometer. No metrics endpoint is exposed in this project, so they are not visible |
| 0 | `ForwardPathFilter` | Only for `forward:` URIs (gateway-local endpoints); unused, all routes use `lb://` |
| 10000 | `RouteToRequestUrlFilter` | Combines the route URI and the rewritten path: `lb://customer-service` + `/1` → `lb://customer-service/1` |
| 10150 | `ReactiveLoadBalancerClientFilter` | Sees the `lb` scheme, asks Spring Cloud LoadBalancer for an instance and replaces it with a real address: `http://customer-service:8080/1`. If no instance exists → `503` |
| 10151 | `LoadBalancerServiceInstanceCookieFilter` | Only does something when LoadBalancer sticky sessions are enabled; they are not, so it is inactive |
| 2147483646 | `WebsocketRoutingFilter` | Only for `ws://` / `wss://` targets; unused |
| 2147483647 | `NettyRoutingFilter` | Sends the HTTP request to the chosen instance with the Reactor Netty HTTP client and receives the response |
| 2147483647 | `ForwardRoutingFilter` | Only for `forward:` URIs; unused |

### 6.3 Not implemented

Besides `RewritePath`, the only configured filters are the two **default filters**
`RemoveRequestHeader=Cookie` and `RemoveRequestHeader=Authorization` (applied to every route, so
credentials never reach a service, [security.md](security.md) §8). The Spring Security checks run
as WebFilters **before** routing (§3, step 4). No `AddRequestHeader`, `StripPrefix`, `Retry`,
`CircuitBreaker`, `RequestRateLimiter`, `TokenRelay`, CORS, logging or custom (`GlobalFilter`
bean) filters are configured. Each
request writes **no log line** in the gateway when it succeeds; the gateway logs only errors.

---

## 7. Service discovery and load balancing

### 7.1 How the gateway finds services (Consul)

**Service discovery** means finding the current network address of a service by its name.
This project uses **HashiCorp Consul**:

1. Every Spring Boot service, the gateway included, **registers** itself in Consul at startup:
   name `gateway-service`, address `gateway-service`, port 8080, plus an HTTP health check on
   `/actuator/health` every 10 s. The address is the Compose service name, which Docker DNS
   resolves on `consul-net` (set by `SPRING_CLOUD_CONSUL_DISCOVERY_HOSTNAME` in `docker-compose.yml`).
2. When a request hits a route with `uri: lb://product-service`, the gateway's LoadBalancer asks
   Consul's discovery client for the instances of `product-service` (using `CONSUL_APP_TOKEN`).
3. It receives a list like `[product-service:8080]` and sends the request there.

```mermaid
sequenceDiagram
    participant P as product-service
    participant K as Consul
    participant LB as Gateway LoadBalancer
    participant C as Client
    P->>K: register name=product-service, address=product-service, port=8080
    loop every 10 s
        K->>P: GET http://product-service:8080/actuator/health
    end
    C->>LB: GET /product/1 (route uri lb://product-service)
    LB->>K: instances of product-service? (result is cached)
    K-->>LB: [product-service:8080]
    LB->>P: GET /1
```

### 7.2 Load balancing

**Load balancing** means spreading requests over several copies (instances) of the same service.

- The gateway uses Spring Cloud LoadBalancer's default **round-robin** strategy
  (`RoundRobinLoadBalancer` appears in the gateway log): with several instances, each new request
  goes to the next one in turn.
- The instance list is held in the LoadBalancer's **default cache** (the gateway logs a startup
  warning recommending the Caffeine cache for production).
- **In practice there is only one instance per service.** Each service registers in Consul with
  the service ID equal to its name, so a second copy (`docker compose up --scale ...`) would
  overwrite the first one's registration. Round-robin is therefore active but has only one choice.

### 7.3 The discovery locator is disabled

Spring Cloud Gateway can also create routes **automatically** for every service in Consul
(`/account-service/**` → `lb://account-service`). This "discovery locator" is **disabled**
(`discovery.locator.enabled: false`) because, when it was enabled, a Consul configuration refresh
made the automatic routes match every request and break routing, and it exposed Consul itself
through the gateway. The four explicit routes are the only routes.

### 7.4 Health checks and routing (tested)

Consul's health check result is **not** used when choosing an instance. Test: stopping
`product-db` made product-service unhealthy and Consul marked it **critical** within about 2 s, yet
the gateway kept sending every `GET /product/1` to it. Each request waited 10 s (the service's
database connection timeout) and returned `500` from product-service.

The reason: Spring Cloud Consul returns all registered instances unless the property
`spring.cloud.consul.discovery.query-passing` is `true`, and the project does not set it.

> **Tested option, not applied.** Running the gateway with
> `SPRING_CLOUD_CONSUL_DISCOVERY_QUERYPASSING: "true"` made it stop using the critical instance:
> after about 20 s it answered `503 Service Unavailable` immediately instead of a slow `500`, and
> it routed to the service again about 14 s after the database came back. The project configuration
> was left unchanged.

---

## 8. Error handling

### 8.1 Who produces an error?

Errors reach the client from two places, and the JSON shows which one:

- **The gateway itself** (no route, no instance, connection failure): produced by Spring Boot's
  WebFlux error handler. The body contains the **original** path and a **`requestId`** field.
- **A backend service** (its own 4xx/5xx): the gateway passes the status and body through
  **unchanged**. The body contains the **rewritten** path (e.g. `/1`) and **no** `requestId`.

### 8.2 Error situations

```mermaid
flowchart TD
    r([request]) --> m{route matches?}
    m -- no --> e404["404 from gateway"]
    m -- yes --> i{instance registered<br/>in gateway's cached list?}
    i -- no --> e503["503 from gateway<br/>(No servers available)"]
    i -- yes --> c{connection to<br/>instance works?}
    c -- "no (container stopped,<br/>cache not yet refreshed)" --> e500g["500 from gateway<br/>(Connection refused /<br/>No route to host)"]
    c -- yes --> b{backend answers}
    b -- "2xx" --> ok["2xx passed through"]
    b -- "4xx / 5xx" --> pass["error passed through<br/>unchanged"]
```

| Situation | Status | Produced by | Tested example |
|---|---|---|---|
| No route matches | `404` | gateway | `GET /unknown/1` |
| Service has no registered instance | `503` | gateway | product-service stopped (after the cache refresh) |
| Service just stopped, gateway's cached list still has it | `500` | gateway | first requests right after `docker compose stop product-service` (one took 14 s) |
| Service running but unhealthy (e.g. its database is down) | backend's status, usually `500` after 10 s | backend | `product-db` stopped (§7.4) |
| Backend business error | backend's status (`404`, `409`, `422`, `503`…, RFC 9457 problem) | backend | `GET /account/9999` → `404` (unknown id) |
| Wrong method / path inside a service | `400`/`405` | backend | `PUT /account` → `405` |

### 8.3 Timeouts, retries and fallbacks

| Mechanism | Status in this project |
|---|---|
| Response timeout (`httpclient.response-timeout`) | **30 s**: a slower backend gives `504 Gateway Timeout` (before: no limit) |
| Connect timeout (`httpclient.connect-timeout`) | **5000 ms** (before: Netty default; `connection timed out after 30000 ms` was observed) |
| Timeouts between services (OpenFeign) | per dependency, 1-2 s connect, 3-10 s read (order-service, customer-service); a failing dependency answers `503` ([resilience.md](resilience.md) §2.4) |
| Retry filter | **Not implemented** |
| Circuit breaker / fallback (Resilience4j) | **Not in the gateway**; between services: Resilience4j in order-service and customer-service ([resilience.md](resilience.md)) |
| Custom error pages / error format | **Not implemented**; Spring Boot's default JSON error format is used |

Recovery is automatic: when a stopped service starts again and registers in Consul, the gateway
routes to it again within seconds. No gateway restart is needed.

---

## 9. Practical examples

All examples use the real APIs. Outputs are from a fresh installation (demo data only), captured
during testing; later outputs differ as data changes, because it persists in PostgreSQL.

### 9.1 Successful request: read a customer with accounts

```bash
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/customer/withAccounts/1
```

| Step | What happens |
|---|---|
| Route | `/customer/**` → route `customer-service` |
| Rewrite | `/customer/withAccounts/1` → `/withAccounts/1` |
| Target | customer-service (`customer-service:8080`, from Consul) |
| Inside | customer-service reads customer 1 from `customer_db`, then calls account-service **directly** (Feign) for the accounts in `account_db` |
| Response | passed back unchanged |

```json
{"name":"John Scott","type":"NEW","accounts":[{"id":1,"number":"1234567890","balance":50000},{"id":2,"number":"1234567891","balance":50000},{"id":3,"number":"1234567892","balance":50000}],"id":1}
```

### 9.2 Request forwarded to a specific microservice: create and accept an order

```bash
curl -u "admin:$APP_ADMIN_PASSWORD" -X POST localhost:8080/order/ -H 'Content-Type: application/json' \
     -d '{"customerId":2,"productIds":[1,3]}'
# {"accountId":4,"customerId":2,"id":1,"price":2850,"productIds":[1,3],"status":"ACCEPTED"}

curl -u "admin:$APP_ADMIN_PASSWORD" -X PUT localhost:8080/order/1
# {"accountId":4,"customerId":2,"id":1,"price":2850,"productIds":[1,3],"status":"DONE"}
```

```mermaid
sequenceDiagram
    actor C as Client
    participant G as gateway-service
    participant O as order-service
    participant P as product-service
    participant CU as customer-service
    participant A as account-service
    C->>G: POST /order/
    G->>O: POST / (only this call goes through the gateway)
    O->>P: POST /ids (Feign, direct)
    O->>CU: GET /withAccounts/2 (Feign, direct)
    CU->>A: GET /customer/2 (Feign, direct)
    O-->>G: order ACCEPTED, price 2850
    G-->>C: 200
```

The gateway is involved only in the client's call; the three calls order-service makes go
directly from service to service.

### 9.3 Authenticated request

Every example in this section is one: `curl -u "admin:$APP_ADMIN_PASSWORD"` sends HTTP Basic
credentials (load them first with `set -a; . ./.env; set +a`). Without them, or with a read-only
user writing, the gateway answers itself and the service is never called:

```bash
curl -i localhost:8080/product/1
# HTTP/1.1 401 Unauthorized
# Content-Type: application/problem+json
# {"title":"Unauthorized","status":401,"detail":"Authentication required: log in first"}

curl -u "$APP_VIEWER_USERNAME:$APP_VIEWER_PASSWORD" -X POST localhost:8080/product/ \
     -H 'Content-Type: application/json' -d '{"name":"x","price":1}'
# {"title":"Forbidden","status":403,"detail":"Your account is read-only: this action needs the ADMIN role"}
```

The `Authorization` header is removed before the request is forwarded. The web console uses a
session cookie instead ([security.md](security.md) §4).

### 9.4 Error response produced by the gateway: unknown route

```bash
curl -u "admin:$APP_ADMIN_PASSWORD" -i localhost:8080/unknown/1
```

```
HTTP/1.1 404 Not Found
Content-Type: application/json

{"timestamp":"2026-12-06T18:43:32.661Z","path":"/unknown/1","status":404,"error":"Not Found","requestId":"c8eae897-11"}
```

No route matches; nothing is forwarded. Note the original path and the `requestId`.

### 9.5 Error response produced by the gateway: service unavailable

```bash
docker compose stop product-service
curl -u "admin:$APP_ADMIN_PASSWORD" -i localhost:8080/product/1
```

```
HTTP/1.1 503 Service Unavailable
Content-Type: application/json

{"timestamp":"2026-12-06T18:44:49.935Z","path":"/product/1","status":503,"error":"Service Unavailable","requestId":"f729750a-45"}
```

The route matches, but Consul has no instance of `product-service`; the gateway log shows
`No servers available for service: product-service`. (For a few seconds right after the stop, the
same request can instead return `500` while the gateway's cached instance list is refreshed.)
Restart with `docker compose start product-service`.

### 9.6 Error passed through from a backend

```bash
curl -u "admin:$APP_ADMIN_PASSWORD" -i localhost:8080/account/9999
```

```
HTTP/1.1 404 Not Found
Content-Type: application/problem+json

{"detail":"Account 9999 not found","status":404,"title":"Not Found"}
```

The gateway forwarded `GET /9999` to account-service, which has no account 9999. The body is an
RFC 9457 problem without the gateway's `requestId`: it came from the backend. (Before the backend audit, this answered `500`.)

---

## 10. Configuration reference

### 10.1 `gateway-service/src/main/resources/application.yml`

| Property | Value | Effect |
|---|---|---|
| `spring.application.name` | `gateway-service` | Name used to register in Consul and to read the Consul KV folder `config/gateway-service/` |
| `spring.cloud.gateway.server.webflux.routes` | 4 service routes + `block-actuator-prometheus` | The routing table (§4). Gateway 5.x ignores the older `spring.cloud.gateway.routes` prefix |
| `spring.cloud.gateway.server.webflux.discovery.locator.enabled` | `false` | No automatic per-service routes (§7.3) |
| `spring.cloud.consul.host` / `port` | `localhost` / `8500` | Consul address when running outside Docker; Docker sets `SPRING_CLOUD_CONSUL_HOST=consul` |
| `spring.cloud.consul.config.watch.wait-time` | `5` (seconds) | How long each Consul configuration "long poll" waits. Kept below the 10 s read timeout of the gateway's Reactor Netty client used for Consul; the default 55 s caused repeated `ReadTimeoutException` |
| `spring.config.import` | `optional:consul:localhost:8500` | Load extra properties from Consul KV; Docker overrides it to `optional:consul:consul:8500` |
| `logging.level.com.netflix` | `DEBUG` | **No effect**: no `com.netflix` library is on the gateway's classpath (legacy from Netflix Ribbon/Zuul times) |
| `management.security.enabled` | `false` | **No effect**: a Spring Boot 1.x property that no longer exists |

`spring.cloud.gateway.server.webflux.httpclient.connect-timeout` / `response-timeout`: `5000` ms /
`30s` (§8.3). `spring.cloud.gateway.server.webflux.default-filters`: remove `Cookie` and
`Authorization` (§6.3). `app.security.*` (users, lockout) and `server.reactive.session.*` (30 min
timeout, cookie attributes): [security.md](security.md) §2.

Properties **not** set, so their defaults apply: `server.port` (8080), `trusted-proxies` (no forwarded headers, §3), Actuator exposure (only `health`).

### 10.2 `gateway-service/src/main/resources/bootstrap.yml`

**Not loaded.** Spring Boot 4 only reads `bootstrap.yml` when `spring-cloud-starter-bootstrap` is
present, and it is not. Its contents (zone profiles `zone1`/`zone2`, `register: false`, port
`${PORT:8080}`/`9080`) have no effect.

### 10.3 `docker-compose.yml` (service `gateway-service`)

| Setting | Value | Effect |
|---|---|---|
| `image` / `build` | `sample-spring-cloud-consul/gateway-service:1.2`, `MODULE=gateway-service` | Built from the shared `Dockerfile` |
| `ports` | `"${GATEWAY_HOST_PORT:-8080}:8080"` | The only application port published on the host |
| `SPRING_CLOUD_CONSUL_HOST`, `SPRING_CLOUD_CONSUL_PORT` | `consul`, `8500` | Reach Consul by its Docker DNS name |
| `SPRING_CONFIG_IMPORT` | `optional:consul:consul:8500` | Read config from Consul KV |
| `SPRING_CLOUD_CONSUL_DISCOVERY_ACLTOKEN`, `SPRING_CLOUD_CONSUL_CONFIG_ACLTOKEN` | `${CONSUL_APP_TOKEN}` | Consul ACL token for registration, discovery and KV reads |
| `SPRING_CLOUD_CONSUL_DISCOVERY_HOSTNAME` | `gateway-service` | Address under which the gateway registers in Consul |
| `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE` | `health` | Overrides the `health,prometheus` of the other services: the gateway's port is public, so it does not expose metrics |
| `SPRING_APPLICATION_JSON` | Consul tag `spring-boot` | Without the `metrics` tag, Prometheus does not scrape the gateway |
| `labels` | `monitoring.log-format: spring-boot` | Alloy joins Java stack traces into one log entry ([supervision.md](supervision.md) §7.2) |
| `JAVA_TOOL_OPTIONS`, `mem_limit` | `-XX:MaxRAMPercentage=75`, `512m` | Memory sizing |
| `healthcheck` | `curl -fsS http://localhost:8080/actuator/health` every 10 s | Docker health status |
| `depends_on` | consul (healthy), consul-init (completed), the 4 services (healthy) | The gateway starts last |
| `APP_ADMIN_*`, `APP_VIEWER_*`, `SESSION_COOKIE_SECURE` | from `.env` | Users and cookie setting ([security.md](security.md) §2); `APP_ADMIN_PASSWORD` is required |
| `networks` | `consul-net`, `frontend-net` | Reached by the frontend's Nginx; cannot reach any database network |

### 10.4 Consul Key/Value

Any Spring property can also be set in Consul KV under `config/gateway-service/<property>` (gateway
only) or `config/application/<property>` (all services); these override `application.yml`. No such
keys exist by default.

### 10.5 Tests

`gateway-service/src/test/java/.../GatewayControllerTest.java` exists, but its only test method is
commented out (`//    @Test`), and it calls `/api/order`, a path that no route matches. It
therefore tests nothing. The gateway behaviour in this document was verified against the running
stack instead.

---

## 11. Summary

In this project the API gateway is a **configuration-only Spring Cloud Gateway** (reactive,
running on Netty) that acts as the **single public entry point** on `localhost:8080`:

1. A client sends a request such as `GET /product/1`.
2. The gateway matches the first path segment against its **4 routes**
   (`/account`, `/customer`, `/product`, `/order`).
3. The `RewritePath` filter removes that prefix (`/product/1` → `/1`).
4. The LoadBalancer finds the service's instance through **Consul** (`lb://product-service` →
   `product-service:8080`), round-robin over a cached list.
5. Netty forwards the request, and the service answers using its own **PostgreSQL** database.
6. The gateway returns the response unchanged.

| Implemented | Not implemented |
|---|---|
| Path-based routing (4 routes) | JWT / OAuth2 / API keys (users come from `.env`) |
| Login (session + HTTP Basic), roles, CSRF, lockout ([security.md](security.md)) | Authentication between services |
| Prefix removal (`RewritePath`) | CORS, rate limiting, HTTPS |
| Consul service discovery + client-side load balancing | Health-aware routing (`query-passing`), scaling to several instances |
| Gateway-generated `404` / `503` errors, backend errors passed through | Timeouts, retries, circuit breakers, fallbacks |
| Hiding internal services and databases (network isolation) | Request logging, metrics endpoint, forwarded headers |

Service-to-service calls (OpenFeign) and database access do **not** pass through the gateway; it
handles only traffic coming from outside the Docker network.
