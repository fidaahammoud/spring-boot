// Unit tests for login: AuthService, guards, auth interceptor, *appIfAdmin and the login page.

import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, provideZonelessChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MATERIAL_ANIMATIONS } from '@angular/material/core';
import { Router, provideRouter } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { settle } from '../../../testing/test-providers';
import { LoginPage } from '../../features/auth/login-page';
import { CustomerApi } from '../api/customer-api';
import { apiErrorInterceptor } from '../http/api-error.interceptor';
import { authGuard, guestGuard } from './auth.guards';
import { authInterceptor } from './auth.interceptor';
import { AuthService } from './auth.service';
import { IfAdmin } from './if-admin.directive';

@Component({ template: '' })
class Blank {}

@Component({
  imports: [IfAdmin],
  template: `<button *appIfAdmin id="write">Delete</button><span id="read">Read</span>`,
})
class Host {}

const ADMIN = { username: 'admin', roles: ['ADMIN'] };
const VIEWER = { username: 'viewer', roles: ['VIEWER'] };
const UNAUTHORIZED = { status: 401, statusText: 'Unauthorized' };

/** The real AuthService, guards and interceptors against the testing backend. */
function setUp() {
  TestBed.configureTestingModule({
    providers: [
      provideZonelessChangeDetection(),
      provideHttpClient(withInterceptors([authInterceptor, apiErrorInterceptor])),
      provideHttpClientTesting(),
      provideRouter([
        { path: 'login', component: LoginPage, canActivate: [guestGuard] },
        {
          path: '',
          canActivateChild: [authGuard],
          children: [
            { path: 'dashboard', component: Blank },
            { path: 'orders/:id', component: Blank },
          ],
        },
      ]),
      { provide: MATERIAL_ANIMATIONS, useValue: { animationsDisabled: true } },
    ],
  });
  return {
    auth: TestBed.inject(AuthService),
    router: TestBed.inject(Router),
    http: TestBed.inject(HttpTestingController),
  };
}

describe('Authentication', () => {
  afterEach(() => {
    TestBed.inject(HttpTestingController).verify();
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/';
  });

  it('asks the gateway once who is logged in and caches the answer', async () => {
    const { auth, http } = setUp();
    const first = firstValueFrom(auth.session());
    http.expectOne('/api/auth/me').flush(ADMIN);
    expect(await first).toEqual(ADMIN);
    expect(await firstValueFrom(auth.session())).toEqual(ADMIN); // no second request
    expect(auth.isAdmin()).toBe(true);
  });

  it('treats a 401 from /auth/me as "not logged in"', async () => {
    const { auth, http } = setUp();
    const result = firstValueFrom(auth.session());
    http.expectOne('/api/auth/me').flush(null, UNAUTHORIZED);
    expect(await result).toBeNull();
    expect(auth.isAdmin()).toBe(false);
  });

  it('logs in with a form post that carries the CSRF token from the cookie', async () => {
    const { auth, http } = setUp();
    document.cookie = 'XSRF-TOKEN=csrf-123; path=/';
    const result = firstValueFrom(auth.login('viewer', 's3cret&=x'));
    http.expectOne('/api/auth/me').flush(null, UNAUTHORIZED);
    const post = http.expectOne('/api/auth/login');
    expect(post.request.method).toBe('POST');
    expect(post.request.headers.get('Content-Type')).toBe('application/x-www-form-urlencoded');
    expect(post.request.headers.get('X-XSRF-TOKEN')).toBe('csrf-123');
    expect(post.request.body).toBe('username=viewer&password=s3cret%26%3Dx');
    post.flush(VIEWER);
    expect(await result).toEqual(VIEWER);
    expect(auth.user()).toEqual(VIEWER);
    expect(auth.isAdmin()).toBe(false);
  });

  it('redirects to the login page with the return URL when there is no session', async () => {
    const { router, http } = setUp();
    const navigation = router.navigateByUrl('/orders/7');
    await settle();
    http.expectOne('/api/auth/me').flush(null, UNAUTHORIZED);
    await navigation;
    await settle();
    expect(router.url).toBe('/login?returnUrl=%2Forders%2F7');
  });

  it('lets a logged-in user in and keeps them away from the login page', async () => {
    const { router, http } = setUp();
    const navigation = router.navigateByUrl('/orders/7');
    await settle();
    http.expectOne('/api/auth/me').flush(ADMIN);
    expect(await navigation).toBe(true);
    await router.navigateByUrl('/login');
    expect(router.url).toBe('/dashboard');
  });

  it('sends the user to the login page when an API call answers 401 (session ended)', async () => {
    const { auth, router, http } = setUp();
    const navigation = router.navigateByUrl('/orders/7');
    await settle();
    http.expectOne('/api/auth/me').flush(ADMIN);
    await navigation;
    const failed = firstValueFrom(TestBed.inject(CustomerApi).list()).catch((e: unknown) => e);
    http
      .expectOne('/api/customer/')
      .flush({ status: 401, detail: 'Authentication required: log in first' }, UNAUTHORIZED);
    expect(await failed).toMatchObject({ status: 401, title: 'Not signed in' });
    await settle();
    expect(auth.user()).toBeNull();
    expect(router.url).toBe('/login?returnUrl=%2Forders%2F7');
  });

  it('logs out and returns to the login page even if the call fails', async () => {
    const { auth, router, http } = setUp();
    const navigation = router.navigateByUrl('/dashboard');
    await settle();
    http.expectOne('/api/auth/me').flush(ADMIN);
    await navigation;
    const done = firstValueFrom(auth.logout(), { defaultValue: undefined });
    const req = http.expectOne('/api/auth/logout');
    expect(req.request.method).toBe('POST');
    req.flush(null, { status: 503, statusText: 'Service Unavailable' });
    await done;
    await settle();
    expect(auth.user()).toBeNull();
    expect(router.url).toBe('/login');
  });

  it('shows write actions only to administrators', async () => {
    const { auth, http } = setUp();
    const fixture = TestBed.createComponent(Host);
    const element = fixture.nativeElement as HTMLElement;
    await settle();
    expect(element.querySelector('#write')).toBeNull(); // unknown session: hidden
    expect(element.querySelector('#read')).not.toBeNull();
    const session = firstValueFrom(auth.refresh());
    http.expectOne('/api/auth/me').flush(ADMIN);
    await session;
    await settle();
    expect(element.querySelector('#write')).not.toBeNull();
  });
});

describe('LoginPage', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  async function open(returnUrl?: string) {
    const { router, http } = setUp();
    const fixture = TestBed.createComponent(LoginPage);
    if (returnUrl) fixture.componentRef.setInput('returnUrl', returnUrl);
    await settle();
    const element = fixture.nativeElement as HTMLElement;
    const type = (name: string, value: string) => {
      const input = element.querySelector<HTMLInputElement>(`input[formcontrolname="${name}"]`)!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    const submit = async () => {
      element.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
      await settle();
    };
    return { router, http, element, type, submit };
  }

  it('validates the fields before calling the gateway', async () => {
    const { element, submit } = await open();
    await submit();
    expect(element.textContent).toContain('Enter your username.');
    expect(element.textContent).toContain('Enter your password.');
  });

  it('shows the gateway message on wrong credentials and clears the password', async () => {
    const { http, element, type, submit } = await open();
    type('username', 'admin');
    type('password', 'wrong');
    await submit();
    http.expectOne('/api/auth/me').flush(null, UNAUTHORIZED);
    http
      .expectOne('/api/auth/login')
      .flush({ status: 401, detail: 'Invalid username or password' }, UNAUTHORIZED);
    await settle();
    expect(element.querySelector('[data-testid="login-error"]')?.textContent).toContain(
      'Invalid username or password',
    );
    expect(
      element.querySelector<HTMLInputElement>('input[formcontrolname="password"]')!.value,
    ).toBe('');
  });

  it('opens the requested page after signing in, but never an external URL', async () => {
    const first = await open('/orders/7');
    first.type('username', ' admin ');
    first.type('password', 'pw');
    await first.submit();
    first.http.expectOne('/api/auth/me').flush(null, UNAUTHORIZED);
    const post = first.http.expectOne('/api/auth/login');
    expect(post.request.body).toBe('username=admin&password=pw');
    post.flush(ADMIN);
    await settle();
    expect(first.router.url).toBe('/orders/7');
  });

  it('ignores a return URL pointing to another site', async () => {
    const { router, http, type, submit } = await open('//evil.example/phish');
    type('username', 'admin');
    type('password', 'pw');
    await submit();
    http.expectOne('/api/auth/me').flush(null, UNAUTHORIZED);
    http.expectOne('/api/auth/login').flush(ADMIN);
    await settle();
    expect(router.url).toBe('/dashboard');
  });
});
