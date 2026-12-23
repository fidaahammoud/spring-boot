// ApiError: one error shape for the whole UI (status, title, readable message, field errors),
// built from any backend/gateway/network error.

import { HttpErrorResponse } from '@angular/common/http';
import { ProblemDetails } from '../models/problem-details';

/** Short, user-facing headline per HTTP status (the backend `detail` gives the specifics). */
const HEADLINES: Readonly<Record<number, string>> = {
  0: 'Server unreachable',
  400: 'Invalid input',
  401: 'Not signed in',
  403: 'Not allowed',
  404: 'Not found',
  405: 'Operation not supported',
  409: 'Action not allowed',
  422: 'Invalid customer or product',
  500: 'Unexpected server error',
  502: 'Service unavailable',
  503: 'Service unavailable',
  504: 'The server took too long to answer',
};

/** Explanation used when the server sent no usable `detail`. */
const FALLBACK_DETAILS: Readonly<Record<number, string>> = {
  0: 'The application could not reach the API gateway. Check your connection and that the backend is running.',
  400: 'The request contains invalid values.',
  401: 'Your session has ended. Sign in again.',
  403: 'Your account is not allowed to do this.',
  404: 'The requested item does not exist (it may have been deleted).',
  409: 'The request conflicts with the current state of the data.',
  422: 'The order refers to a customer or product that does not exist.',
  500: 'The server failed to process the request.',
  502: 'A backend service is unavailable. Try again in a moment.',
  503: 'A backend service is unavailable. Try again in a moment.',
  504: 'A backend service did not answer in time. Try again in a moment.',
};

/**
 * Every failed API call surfaces as an `ApiError` (see apiErrorInterceptor): one shape for the
 * components, whatever produced the error (service problem body, gateway error, network failure).
 */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly title: string,
    readonly detail: string,
    readonly fieldErrors: Readonly<Record<string, string>> = {},
  ) {
    super(detail);
    this.name = 'ApiError';
  }

  get isNotFound(): boolean {
    return this.status === 404;
  }

  get isConflict(): boolean {
    return this.status === 409;
  }

  get isUnavailable(): boolean {
    return this.status === 0 || this.status === 502 || this.status === 503 || this.status === 504;
  }

  /** Headline + detail, for toasts. */
  get summary(): string {
    return `${this.title}: ${this.detail}`;
  }

  static from(error: unknown): ApiError {
    if (error instanceof ApiError) return error;
    if (error instanceof HttpErrorResponse) return fromHttp(error);
    return new ApiError(
      -1,
      'Unexpected error',
      error instanceof Error ? error.message : String(error),
    );
  }
}

function fromHttp(response: HttpErrorResponse): ApiError {
  const status = response.status;
  const problem = asProblem(response.error);
  const title = HEADLINES[status] ?? (status >= 500 ? 'Server error' : 'Request failed');
  const fieldErrors = problem?.errors ?? {};
  let detail =
    cleanDetail(problem?.detail) ??
    FALLBACK_DETAILS[status] ??
    `The server answered with status ${status}.`;
  // A 400 caused by Bean Validation carries the useful part in `errors`.
  const fields = Object.entries(fieldErrors);
  if (fields.length > 0 && detail === 'Invalid request content') {
    detail = fields.map(([field, message]) => `${field} ${message}`).join('; ');
  }
  return new ApiError(status, title, detail, fieldErrors);
}

function asProblem(body: unknown): ProblemDetails | null {
  if (body && typeof body === 'object') return body as ProblemDetails;
  if (typeof body === 'string' && body.trim().startsWith('{')) {
    try {
      return JSON.parse(body) as ProblemDetails;
    } catch {
      return null;
    }
  }
  return null;
}

/** Spring's generic details ("Failed to read request") are less helpful than our fallbacks. */
function cleanDetail(detail: string | undefined): string | null {
  if (!detail || !detail.trim()) return null;
  if (detail === 'Failed to read request') return 'The request body is malformed.';
  return detail.trim();
}
