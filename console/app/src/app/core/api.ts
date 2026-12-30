import { HttpClient, HttpErrorResponse, type HttpInterceptorFn } from '@angular/common/http';
import { inject, Service } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { Session } from './session';

/** Rechazos en los que el servidor asegura que no hizo nada. */
const NOTHING_DONE = new Set([
  'rate_limited', 'saturated', 'circuit_open', 'unreachable', 'identity_unavailable', 'foreign_origin', 'no_session', 'token_rejected',
]);

export class ApiError extends Error {
  constructor(
    /** 0 si no hubo respuesta. */
    readonly status: number,
    readonly reason: string | null,
    /** Con él se encuentra la petición en las trazas. */
    readonly correlationId: string | null,
    readonly retryAfterMs: number,
    /** Estado actual del elemento, si el servidor lo dice al rechazar un cambio. */
    readonly state: string | null,
  ) {
    super(`HTTP ${status} ${reason ?? ''}`);
  }

  /** Verdadero si una decisión pudo aplicarse aunque no llegara la respuesta. */
  get uncertain(): boolean {
    return (this.status === 0 || this.status >= 500) && !NOTHING_DONE.has(this.reason ?? '');
  }
}

/** Demuestra al servidor que la petición la hace esta página. */
export const consoleHeader: HttpInterceptorFn = (request, next) =>
  next(request.clone({ setHeaders: { 'X-EIRP-Console': '1' } }));

@Service()
export class Api {
  readonly #http = inject(HttpClient);
  readonly #session = inject(Session);

  get<T>(path: string): Promise<T> {
    return this.#ask(firstValueFrom(this.#http.get<T>(path)));
  }

  post<T>(path: string, body: object = {}): Promise<T> {
    return this.#ask(firstValueFrom(this.#http.post<T>(path, body)));
  }

  async #ask<T>(answer: Promise<T>): Promise<T> {
    try {
      return await answer;
    } catch (error) {
      const failure = toApiError(error);
      if (failure.status === 401) {
        this.#session.expired();
      }
      throw failure;
    }
  }
}

export function toApiError(error: unknown): ApiError {
  if (!(error instanceof HttpErrorResponse)) {
    return new ApiError(0, null, null, 0, null);
  }
  const problem = (typeof error.error === 'object' ? error.error : null) as { reason?: string; state?: string } | null;
  return new ApiError(
    error.status,
    problem?.reason ?? null,
    error.headers.get('X-Correlation-Id'),
    Number(error.headers.get('Retry-After') ?? 0) * 1000,
    problem?.state ?? null,
  );
}
