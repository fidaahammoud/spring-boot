// Unit tests for the shared components.

import { TestBed } from '@angular/core/testing';
import { ApiError } from '../../core/http/api-error';
import { EmptyState } from './empty-state';
import { ErrorState } from './error-state';
import { OrderStatusBadge } from './order-status-badge';

describe('shared components', () => {
  it('OrderStatusBadge renders the label and tone of a status', async () => {
    const fixture = TestBed.createComponent(OrderStatusBadge);
    fixture.componentRef.setInput('status', 'PROCESSING');
    await fixture.whenStable();
    const badge = (fixture.nativeElement as HTMLElement).querySelector('.badge')!;
    expect(badge.textContent).toContain('Payment processing');
    expect(badge.classList).toContain('badge-warning');
  });

  it('EmptyState shows its title and message', async () => {
    const fixture = TestBed.createComponent(EmptyState);
    fixture.componentRef.setInput('title', 'Nothing');
    fixture.componentRef.setInput('message', 'Add something');
    await fixture.whenStable();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Add something');
  });

  it('ErrorState shows the error and emits retry', async () => {
    const fixture = TestBed.createComponent(ErrorState);
    fixture.componentRef.setInput(
      'error',
      new ApiError(503, 'Service unavailable', 'account-service is down'),
    );
    let retried = false;
    fixture.componentInstance.retry.subscribe(() => (retried = true));
    await fixture.whenStable();
    const element = fixture.nativeElement as HTMLElement;
    expect(element.textContent).toContain('account-service is down');
    element.querySelector('button')!.click();
    expect(retried).toBe(true);
  });
});
