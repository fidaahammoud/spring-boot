// Unit tests: ApiError.from turns the different backend error formats into readable messages.

import { HttpErrorResponse } from '@angular/common/http';
import { ApiError } from './api-error';

const response = (status: number, error: unknown) =>
  new HttpErrorResponse({ status, error, url: '/api/x', statusText: 'x' });

describe('ApiError.from', () => {
  it('uses the RFC 9457 detail of a service problem', () => {
    const error = ApiError.from(
      response(409, {
        title: 'Conflict',
        status: 409,
        detail: 'Customer 1 still has 3 account(s): delete them first',
      }),
    );
    expect(error.status).toBe(409);
    expect(error.title).toBe('Action not allowed');
    expect(error.detail).toBe('Customer 1 still has 3 account(s): delete them first');
    expect(error.isConflict).toBe(true);
  });

  it('turns validation errors into a readable detail and keeps them per field', () => {
    const error = ApiError.from(
      response(400, {
        title: 'Bad Request',
        status: 400,
        detail: 'Invalid request content',
        errors: { name: 'must not be blank', price: 'must be greater than or equal to 0' },
      }),
    );
    expect(error.title).toBe('Invalid input');
    expect(error.detail).toBe('name must not be blank; price must be greater than or equal to 0');
    expect(error.fieldErrors).toEqual({
      name: 'must not be blank',
      price: 'must be greater than or equal to 0',
    });
  });

  it.each([
    [404, 'Not found'],
    [422, 'Invalid customer or product'],
    [503, 'Service unavailable'],
    [504, 'The server took too long to answer'],
  ])('gives status %i the headline "%s"', (status, title) => {
    expect(ApiError.from(response(status, { status, detail: 'd' })).title).toBe(title);
  });

  it('falls back to a message when the gateway answers without a problem body', () => {
    const error = ApiError.from(
      response(503, {
        timestamp: 'now',
        path: '/order/',
        status: 503,
        error: 'Service Unavailable',
        requestId: 'a',
      }),
    );
    expect(error.isUnavailable).toBe(true);
    expect(error.detail).toContain('backend service is unavailable');
  });

  it('parses a problem sent as text', () => {
    const error = ApiError.from(
      response(422, '{"status":422,"detail":"Unknown product ids: [99]"}'),
    );
    expect(error.detail).toBe('Unknown product ids: [99]');
  });

  it('explains a network failure (status 0)', () => {
    const error = ApiError.from(response(0, new ProgressEvent('error')));
    expect(error.title).toBe('Server unreachable');
    expect(error.isUnavailable).toBe(true);
  });

  it('replaces Spring\'s generic "Failed to read request"', () => {
    expect(
      ApiError.from(response(400, { status: 400, detail: 'Failed to read request' })).detail,
    ).toBe('The request body is malformed.');
  });

  it('returns the same instance for an ApiError and wraps unknown values', () => {
    const original = new ApiError(409, 't', 'd');
    expect(ApiError.from(original)).toBe(original);
    expect(ApiError.from(new Error('boom')).detail).toBe('boom');
    expect(original.summary).toBe('t: d');
  });
});
