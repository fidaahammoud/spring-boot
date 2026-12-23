# Commerce Console (Angular frontend)

Web UI for the microservices in this repository. It uses the real APIs through the Spring Cloud
Gateway. Full documentation: [docs/frontend.md](../docs/frontend.md).

| Task | Command |
|---|---|
| Run with the whole stack (Nginx, port 4200) | `docker compose up --build -d` (repository root) |
| Dev server (gateway on `localhost:8080` must be up) | `npm ci && npm start` → http://localhost:4200 |
| Production build | `npm run build` → `dist/frontend/browser` |
| Unit tests (Vitest) | `npm test` |
| End-to-end tests (Playwright in Docker, stack running) | `npm run e2e:docker` |
