/** Roles checked by the gateway: ADMIN reads and writes, VIEWER only reads. */
export type Role = 'ADMIN' | 'VIEWER';

/** `GET /auth/me` and the body of a successful `POST /auth/login`. */
export interface CurrentUser {
  username: string;
  roles: Role[];
}
