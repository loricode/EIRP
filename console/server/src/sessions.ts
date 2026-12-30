import { randomBytes } from 'node:crypto';
import { Rejected, Unavailable, type Identity, type Tokens, type User } from './identity.ts';

export const MAX_SESSION_MS = 10 * 60 * 60 * 1000;
/** Se renueva un poco antes: el token no debe caducar de camino al servicio. */
const RENEWAL_MARGIN_MS = 10_000;
const CLEANUP_MS = 60_000;

/** La sesión ya no existe. Hay que volver a identificarse. */
export class SessionEnded extends Error {}

export class Session {
  readonly id = randomBytes(32).toString('base64url');
  tokens: Tokens;
  readonly endsAt: number;
  renewal: Promise<void> | null = null;
  ended = false;

  constructor(tokens: Tokens, endsAt: number) {
    this.tokens = tokens;
    this.endsAt = endsAt;
  }

  get user(): User {
    return this.tokens.user;
  }

  /** Nulo si sus permisos ya no se pueden dar por buenos. */
  permitted(now: number): string[] | null {
    return !this.ended && now < this.tokens.accessExpiresAt && now < this.endsAt ? this.user.permissions : null;
  }
}

/** Sesiones en memoria. Los tokens no salen de aquí más que hacia el gateway. */
export class Sessions {
  readonly #sessions = new Map<string, Session>();
  readonly #identity: Identity;
  readonly #now: () => number;
  readonly #cleanup: NodeJS.Timeout;
  onEnd: (session: Session) => void = () => {};

  constructor(identity: Identity, now: () => number = Date.now) {
    this.#identity = identity;
    this.#now = now;
    this.#cleanup = setInterval(() => this.removeExpired(), CLEANUP_MS).unref();
  }

  create(tokens: Tokens): Session {
    const session = new Session(tokens, this.#now() + MAX_SESSION_MS);
    this.#sessions.set(session.id, session);
    return session;
  }

  find(id: string | undefined): Session | undefined {
    const session = id === undefined ? undefined : this.#sessions.get(id);
    if (session && this.#now() >= session.endsAt) {
      this.#remove(session);
      return undefined;
    }
    return session;
  }

  /** Token vigente. Lanza {@link SessionEnded} o {@link Unavailable}. */
  async accessToken(session: Session): Promise<string> {
    if (session.tokens.accessExpiresAt - this.#now() <= RENEWAL_MARGIN_MS) {
      // Cada token de renovación vale una vez, y usarlo dos veces termina la sesión: todos esperan a la misma.
      session.renewal ??= this.#renew(session).finally(() => (session.renewal = null));
      await session.renewal;
    }
    if (session.ended) {
      throw new SessionEnded();
    }
    return session.tokens.access;
  }

  async #renew(session: Session): Promise<void> {
    try {
      session.tokens = await this.#identity.renew(session.tokens.refresh);
    } catch (error) {
      if (error instanceof Rejected) {
        this.#remove(session);
        throw new SessionEnded();
      }
      if (this.#now() >= session.tokens.accessExpiresAt) {
        throw error instanceof Unavailable ? error : new Unavailable(String(error));
      }
      // Al actual aún le queda un poco.
    }
  }

  /** Devuelve falso si el servidor de identidad no pudo terminar la suya. */
  async end(session: Session): Promise<boolean> {
    this.#remove(session);
    await session.renewal?.catch(() => {}); // Tras una renovación a medias, el token que vale es el nuevo.
    try {
      await this.#identity.end(session.tokens.refresh);
      return true;
    } catch {
      return false;
    }
  }

  /** La sustituye otra del mismo navegador. */
  discard(session: Session): void {
    this.#remove(session);
  }

  removeExpired(): void {
    for (const session of this.#sessions.values()) {
      if (this.#now() >= Math.min(session.endsAt, Math.max(session.tokens.refreshExpiresAt, session.tokens.accessExpiresAt))) {
        this.#remove(session);
      }
    }
  }

  get size(): number {
    return this.#sessions.size;
  }

  close(): void {
    clearInterval(this.#cleanup);
  }

  #remove(session: Session): void {
    session.ended = true;
    if (this.#sessions.delete(session.id)) {
      this.onEnd(session);
    }
  }
}
