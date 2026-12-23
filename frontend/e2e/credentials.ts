// E2E: usernames/passwords for the tests (read from the environment or the root .env file)
// and the paths of the saved sessions in .auth/.

import { readFileSync } from 'node:fs';

/**
 * Console accounts for the e2e run: environment first, then the repository's .env (the same
 * values the gateway gets from Docker Compose). `npm run e2e:docker` mounts .env read-only and
 * points E2E_ENV_FILE at it.
 */
function fromEnvFile(): Record<string, string> {
  const file = process.env['E2E_ENV_FILE'] ?? '../.env';
  try {
    return Object.fromEntries(
      readFileSync(file, 'utf8')
        .split(/\r?\n/)
        .map((line) => line.match(/^\s*([A-Z0-9_]+)\s*=\s*(.*?)\s*$/))
        .filter((m): m is RegExpMatchArray => m !== null)
        .map(([, key, value]) => [key, value.replace(/^(['"])(.*)\1$/, '$2')]),
    );
  } catch {
    return {};
  }
}

const file = fromEnvFile();
const get = (key: string): string => process.env[key] || file[key] || '';

export interface Credentials {
  username: string;
  password: string;
}

export const ADMIN: Credentials = {
  username: get('APP_ADMIN_USERNAME') || 'admin',
  password: get('APP_ADMIN_PASSWORD'),
};

/** `null` when no read-only user is configured (it is optional). */
export const VIEWER: Credentials | null = get('APP_VIEWER_USERNAME') && get('APP_VIEWER_PASSWORD')
  ? { username: get('APP_VIEWER_USERNAME'), password: get('APP_VIEWER_PASSWORD') }
  : null;

/** Saved browser sessions (cookies), written by auth.setup.ts; git-ignored. */
export const ADMIN_STATE = '.auth/admin.json';
export const VIEWER_STATE = '.auth/viewer.json';
