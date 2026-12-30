import { DestroyRef, effect, inject, signal, untracked, type Signal } from '@angular/core';
import { Api, ApiError, toApiError } from './api';
import { Live, type ChangeType } from './live';

const WITH_NOTICES_MS = 60_000;
const WITHOUT_NOTICES_MS = 10_000;
const MIN_BETWEEN_MS = 1_000;
const FIRST_RETRY_MS = 2_000;
const MAX_RETRY_MS = 15_000;

/** Datos del servidor que se mantienen al día solos. */
export interface Query<T> {
  /** Los últimos recibidos. Se conservan aunque la siguiente consulta falle. */
  readonly data: Signal<T | undefined>;
  /** Fallo de la última consulta, o nulo si fue bien. */
  readonly error: Signal<ApiError | null>;
  readonly updatedAt: Signal<Date | null>;
  readonly retryAt: Signal<Date | null>;
  refresh(): void;
}

export interface Interest {
  /** Nulo: todavía no hay nada que consultar. */
  path: () => string | null;
  /** Avisos que obligan a consultar de nuevo. */
  types: ChangeType[];
  /** Para que solo importen los de un elemento concreto. */
  id?: () => string;
}

/** Consulta ahora, cuando llega un aviso, al recuperar los avisos y cada cierto tiempo. */
export function query<T>(interest: Interest): Query<T> {
  const api = inject(Api);
  const live = inject(Live);
  const data = signal<T | undefined>(undefined);
  const error = signal<ApiError | null>(null);
  const updatedAt = signal<Date | null>(null);
  const retryAt = signal<Date | null>(null);
  let refresher: Refresher | null = null;

  effect(() => {
    const path = interest.path();
    untracked(() => {
      refresher?.stop();
      refresher = null;
      data.set(undefined);
      error.set(null);
      updatedAt.set(null);
      retryAt.set(null);
      if (path === null) {
        return;
      }
      const current = new Refresher(
        async () => {
          try {
            const answer = await api.get<T>(path);
            if (refresher === current) {
              data.set(answer);
              error.set(null);
              updatedAt.set(new Date());
            }
            return 0;
          } catch (cause) {
            const failure = cause instanceof ApiError ? cause : toApiError(cause);
            if (refresher === current) {
              error.set(failure);
            }
            return failure;
          }
        },
        () => live.working(),
        (at) => refresher === current && retryAt.set(at),
      );
      refresher = current;
      current.request();
    });
  });
  // Mientras no hubo avisos pudo cambiar cualquier cosa; y si dejan de llegar, hay que consultar más a menudo.
  effect(() => {
    live.working();
    untracked(() => refresher?.request());
  });
  const subscription = live.changes.subscribe((changes) => {
    const id = interest.id?.();
    if (changes.some((one) => interest.types.includes(one.type) && (!id || !one.id || one.id === id))) {
      refresher?.request();
    }
  });
  inject(DestroyRef).onDestroy(() => {
    subscription.unsubscribe();
    refresher?.stop();
  });
  return { data, error, updatedAt, retryAt, refresh: () => refresher?.request() };
}

/** Decide cuándo consultar. Nunca hay dos consultas a la vez ni más de una por segundo. */
export class Refresher {
  readonly #load: () => Promise<ApiError | 0>;
  readonly #noticesWork: () => boolean;
  readonly #waiting: (retryAt: Date | null) => void;
  #timer: ReturnType<typeof setTimeout> | undefined;
  #loading = false;
  #again = false;
  #stopped = false;
  #failures = 0;
  #notBefore = 0;

  constructor(load: () => Promise<ApiError | 0>, noticesWork: () => boolean, waiting: (retryAt: Date | null) => void = () => {}) {
    this.#load = load;
    this.#noticesWork = noticesWork;
    this.#waiting = waiting;
  }

  request(): void {
    if (this.#loading) {
      this.#again = true; // La que está en curso pudo leer los datos antes del cambio.
    } else {
      this.#schedule(0);
    }
  }

  stop(): void {
    this.#stopped = true;
    clearTimeout(this.#timer);
  }

  #schedule(delay: number): void {
    clearTimeout(this.#timer);
    if (!this.#stopped) {
      this.#timer = setTimeout(() => void this.#run(), Math.max(delay, this.#notBefore - Date.now()));
    }
  }

  async #run(): Promise<void> {
    this.#loading = true;
    this.#again = false;
    this.#notBefore = Date.now() + MIN_BETWEEN_MS;
    const failure = await this.#load();
    this.#loading = false;
    if (failure === 0) {
      this.#failures = 0;
      this.#waiting(null);
      this.#schedule(this.#again ? 0 : this.#noticesWork() ? WITH_NOTICES_MS : WITHOUT_NOTICES_MS);
      return;
    }
    const wait = Math.max(failure.retryAfterMs, Math.min(MAX_RETRY_MS, FIRST_RETRY_MS * 2 ** this.#failures++));
    if (failure.retryAfterMs > 0) {
      this.#notBefore = Date.now() + failure.retryAfterMs; // Ni siquiera un aviso adelanta la siguiente.
    }
    if (!this.#stopped) {
      this.#waiting(new Date(Date.now() + wait));
    }
    this.#schedule(wait);
  }
}
