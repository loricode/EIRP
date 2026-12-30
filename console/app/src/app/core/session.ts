import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { computed, DOCUMENT, inject, Service, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';

export type Permission =
  | 'incidents:read' | 'incidents:operate' | 'failures:read' | 'failures:operate' | 'catalog:read' | 'audit:read';

interface User {
  name: string;
  permissions: string[];
  grafanaUrl: string;
}

export type SessionState = 'open' | 'expired' | 'closed' | 'unavailable';

const LAST_REDIRECT = 'eirp.login';
const LOOP_MS = 5_000;

/**
 * Quién usa la consola y qué puede hacer. Sirve para no ofrecer lo que será rechazado: quien decide es cada
 * servicio, con su token, que nunca llega aquí.
 */
@Service()
export class Session {
  readonly #http = inject(HttpClient);
  readonly #document = inject(DOCUMENT);
  readonly #user = signal<User | null>(null);
  readonly state = signal<SessionState>('open');
  readonly name = computed(() => this.#user()?.name ?? '');
  readonly grafanaUrl = computed(() => this.#user()?.grafanaUrl ?? '');

  can(permission: Permission): boolean {
    return this.#user()?.permissions.includes(permission) ?? false;
  }

  /** Se llama antes de mostrar nada. */
  async load(): Promise<void> {
    try {
      this.#user.set(await firstValueFrom(this.#http.get<User>('/session')));
      this.state.set('open');
    } catch (error) {
      if (error instanceof HttpErrorResponse && error.status === 401) {
        this.login();
      } else {
        this.state.set('unavailable');
      }
    }
  }

  /** Si hay un texto a medio escribir no se abandona la página: se avisa y la persona decide. */
  expired(): void {
    if (this.state() !== 'open') {
      return;
    }
    this.state.set('expired');
    if (!this.#document.querySelector('dialog[open]')) {
      this.login();
    }
  }

  login(): void {
    const { location, sessionStorage } = this.#document.defaultView!;
    const last = Number(sessionStorage.getItem(LAST_REDIRECT));
    if (Date.now() - last < LOOP_MS) {
      this.state.set('unavailable'); // Acaba de volver y sigue sin sesión: insistir no ayuda.
      return;
    }
    sessionStorage.setItem(LAST_REDIRECT, String(Date.now()));
    location.assign(`/auth/login?returnTo=${encodeURIComponent(location.pathname + location.search)}`);
  }

  /** Falso si la sesión del servidor de identidad pudo quedar abierta. */
  async logout(): Promise<boolean> {
    this.state.set('closed');
    this.#user.set(null);
    this.#document.defaultView!.sessionStorage.removeItem(LAST_REDIRECT);
    try {
      return (await firstValueFrom(this.#http.post<{ complete: boolean }>('/auth/logout', {}))).complete;
    } catch {
      return false;
    }
  }
}
