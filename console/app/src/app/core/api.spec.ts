import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Api, ApiError, consoleHeader } from './api';
import { Session } from './session';

describe('Api', () => {
  const expired = vi.fn();
  let api: Api;
  let server: HttpTestingController;

  beforeEach(() => {
    expired.mockClear();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([consoleHeader])),
        provideHttpClientTesting(),
        { provide: Session, useValue: { expired } },
      ],
    });
    api = TestBed.inject(Api);
    server = TestBed.inject(HttpTestingController);
  });

  it.each([
    [409, null, false],
    [429, 'rate_limited', false],
    [503, 'circuit_open', false],
    [503, 'unreachable', false],
    [503, 'identity_unavailable', false],
    [503, null, true],
    [504, 'timeout', true],
    [500, null, true],
  ])('%i %s: ¿pudo aplicarse? %s', async (status, reason, uncertain) => {
    const answer = api.post('/x').then(() => null, (error: unknown) => error as ApiError);
    const pending = server.expectOne('/x');
    expect(pending.request.headers.get('X-EIRP-Console')).toBe('1');
    pending.flush({ status, reason }, { status, statusText: 'x', headers: { 'X-Correlation-Id': 'c1', 'Retry-After': '7' } });
    const error = await answer;
    expect(error?.uncertain).toBe(uncertain);
    expect(error?.correlationId).toBe('c1');
    expect(error?.retryAfterMs).toBe(7_000);
  });

  it('sin respuesta no se sabe', async () => {
    const answer = api.post('/x').then(() => null, (error: unknown) => error as ApiError);
    server.expectOne('/x').error(new ProgressEvent('error'));
    expect((await answer)?.uncertain).toBe(true);
  });

  it('un 401 avisa de que la sesión terminó', async () => {
    const answer = api.get('/x').catch(() => null);
    server.expectOne('/x').flush(null, { status: 401, statusText: 'x' });
    await answer;
    expect(expired).toHaveBeenCalledOnce();
  });
});
