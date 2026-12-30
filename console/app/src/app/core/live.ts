import { DestroyRef, DOCUMENT, inject, Service, signal } from '@angular/core';
import { Subject } from 'rxjs';
import { Session } from './session';

export type ChangeType = 'incident' | 'failure' | 'component';

export interface Change {
  type: ChangeType;
  /** Ausente: pudo cambiar cualquiera. */
  id?: string;
}

type Message = { type: 'status'; live: boolean } | { type: 'changes'; changes: Change[] };

/** El servidor da señales cada 15 s: a la segunda que falta, la conexión está rota aunque siga abierta. */
export const SILENCE_MS = 35_000;
const FIRST_DELAY_MS = 1_000;
const MAX_DELAY_MS = 30_000;
const SESSION_ENDED = 4401;

/** Conexión de avisos. Dice que algo cambió; quien lo muestre debe volver a consultarlo. */
@Service()
export class Live {
  readonly #document = inject(DOCUMENT);
  readonly #session = inject(Session);
  readonly #changes = new Subject<Change[]>();
  #socket: WebSocket | null = null;
  #silence: ReturnType<typeof setTimeout> | undefined;
  #retry: ReturnType<typeof setTimeout> | undefined;
  #failures = 0;

  /** Falso si no pueden llegar avisos, por la conexión o por lo que hay detrás. */
  readonly working = signal(false);
  readonly changes = this.#changes.asObservable();

  constructor() {
    inject(DestroyRef).onDestroy(() => this.stop());
  }

  start(): void {
    const { protocol, host } = this.#document.location;
    const socket = new WebSocket(`${protocol === 'https:' ? 'wss' : 'ws'}://${host}/live`);
    this.#socket = socket;
    this.#expectMessage();
    socket.onmessage = ({ data }) => this.#receive(JSON.parse(String(data)) as Message);
    socket.onclose = ({ code }) => {
      if (code === SESSION_ENDED) {
        this.stop();
        this.#session.expired();
      } else {
        this.#lost();
      }
    };
  }

  stop(): void {
    clearTimeout(this.#silence);
    clearTimeout(this.#retry);
    this.working.set(false);
    if (this.#socket) {
      // Sobre una red rota, cerrarla puede tardar minutos: no se espera.
      this.#socket.onmessage = this.#socket.onclose = null;
      this.#socket.close();
      this.#socket = null;
    }
  }

  #receive(message: Message): void {
    this.#expectMessage();
    if (message.type === 'status') {
      this.#failures = 0;
      this.working.set(message.live);
    } else {
      this.#changes.next(message.changes);
    }
  }

  #expectMessage(): void {
    clearTimeout(this.#silence);
    this.#silence = setTimeout(() => this.#lost(), SILENCE_MS);
  }

  #lost(): void {
    this.stop();
    // Una parte al azar: tras un reinicio, no todas las consolas deben volver a la vez.
    const limit = Math.min(MAX_DELAY_MS, FIRST_DELAY_MS * 2 ** this.#failures++);
    this.#retry = setTimeout(() => this.start(), limit * (0.5 + Math.random() / 2));
  }
}
