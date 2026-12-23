# Commerce Console (Angular) - multi-stage image
#   1. build: compiles the production bundle with the Angular CLI
#   2. runtime: Nginx (unprivileged) serves the static files and proxies /api/ to the gateway
# Built by docker-compose.yml (service "frontend"); context = this folder.

# ---- 1. Build -------------------------------------------------------------------------------
FROM node:22-alpine AS build
WORKDIR /app

# Dependencies first: this layer is reused while package*.json do not change.
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

COPY . .
RUN npx ng build --configuration production

# ---- 2. Runtime -----------------------------------------------------------------------------
FROM nginxinc/nginx-unprivileged:1.29-alpine

# Gateway address inside the Compose network; overridable at run time (no localhost in the image).
ENV GATEWAY_UPSTREAM=gateway-service:8080

# Rendered by the image's entrypoint (envsubst) into /etc/nginx/conf.d/default.conf at start.
COPY nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist/frontend/browser /usr/share/nginx/html

# The unprivileged image runs as uid 101 and listens on 8080.
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz || exit 1
