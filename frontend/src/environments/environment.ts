/**
 * Production settings. The browser always calls the API Gateway through the same origin
 * (`/api/...`): in Docker, Nginx proxies `/api/` to `gateway-service:8080`, so no backend host
 * name or port is compiled into the bundle.
 */
export const environment = {
  production: true,
  apiBaseUrl: '/api',
  /** Display only: the backend stores amounts as unitless integers. */
  currencyCode: 'USD',
  locale: 'en-US',
};
