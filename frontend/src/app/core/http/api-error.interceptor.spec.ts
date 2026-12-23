// Unit tests: the error interceptor converts failures into ApiError and leaves successes alone.

import { HttpClient } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { http, problem, testProviders } from '../../../testing/test-providers';
import { ApiError } from './api-error';

describe('apiErrorInterceptor', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: testProviders() }));
  afterEach(() => http().verify());

  it('lets successful responses through untouched', async () => {
    const result = firstValueFrom(TestBed.inject(HttpClient).get('/api/product/1'));
    http().expectOne('/api/product/1').flush({ id: 1 });
    expect(await result).toEqual({ id: 1 });
  });

  it('converts HTTP failures into ApiError', async () => {
    const result = firstValueFrom(TestBed.inject(HttpClient).get('/api/product/9'));
    const { body, opts } = problem(404, 'Product 9 not found');
    http().expectOne('/api/product/9').flush(body, opts);
    const error = await result.catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).detail).toBe('Product 9 not found');
    expect((error as ApiError).isNotFound).toBe(true);
  });

  it('reports Nginx\'s "gateway down" answer as unavailable', async () => {
    const result = firstValueFrom(TestBed.inject(HttpClient).get('/api/order/'));
    const { body, opts } = problem(
      503,
      'The API gateway is not reachable. Check that the backend containers are running.',
    );
    http().expectOne('/api/order/').flush(body, opts);
    const error = (await result.catch((e: unknown) => e)) as ApiError;
    expect(error.isUnavailable).toBe(true);
    expect(error.detail).toContain('API gateway is not reachable');
  });
});
