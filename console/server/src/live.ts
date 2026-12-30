import type { IncomingMessage, Server } from 'node:http';
import type { Duplex } from 'node:stream';
import { WebSocketServer, type WebSocket } from 'ws';
import type { Change, Listener } from './changes.ts';
import { SessionEnded, type Session, type Sessions } from './sessions.ts';

const PERMISSIONS: Record<Change['type'], string> = {
  incident: 'incidents:read',
  failure: 'failures:read',
  component: 'catalog:read',
};
const MAX_CHANGES = 200;
const MAX_BUFFERED_BYTES = 64 * 1024;
const MAX_CONNECTIONS_PER_SESSION = 20;
/** La página lo distingue de un corte: no debe reconectar, sino volver a identificarse. */
export const SESSION_ENDED = 4401;

export interface LiveOptions {
  sessions: Sessions;
  sessionOf(request: IncomingMessage): Session | undefined;
  publicUrl: string;
  heartbeatMs?: number;
  batchMs?: number;
}

/** Reparte los avisos entre las consolas conectadas. A cada una, solo lo que su dueño puede consultar. */
export class Live implements Listener {
  readonly counters = { delivered: 0, dropped: 0 };
  readonly #server = new WebSocketServer({ noServer: true, maxPayload: 1024 });
  readonly #connections = new Set<Connection>();
  readonly #options: LiveOptions;
  readonly #batchMs: number;
  readonly #heartbeat: NodeJS.Timeout;
  #available = false;

  constructor(options: LiveOptions) {
    this.#options = options;
    this.#batchMs = options.batchMs ?? 1000;
    this.#heartbeat = setInterval(() => this.#beat(), options.heartbeatMs ?? 15_000);
  }

  get connected(): number {
    return this.#connections.size;
  }

  attach(server: Server): void {
    server.on('upgrade', (request, socket, head) => this.#upgrade(request, socket, head));
  }

  #upgrade(request: IncomingMessage, socket: Duplex, head: Buffer): void {
    socket.on('error', () => socket.destroy());
    if (request.url !== '/live') {
      return refuse(socket, '404 Not Found');
    }
    // El navegador deja abrir un WebSocket a cualquier sitio y envía sus cookies: hay que comprobar quién lo abre.
    if (request.headers.origin !== this.#options.publicUrl) {
      return refuse(socket, '403 Forbidden');
    }
    const session = this.#options.sessionOf(request);
    if (!session) {
      return refuse(socket, '401 Unauthorized');
    }
    if ([...this.#connections].filter((one) => one.session === session).length >= MAX_CONNECTIONS_PER_SESSION) {
      return refuse(socket, '429 Too Many Requests');
    }
    this.#server.handleUpgrade(request, socket, head, (webSocket) => this.#open(webSocket, session));
  }

  #open(socket: WebSocket, session: Session): void {
    const connection = new Connection(socket, session, this.#batchMs, this.counters);
    this.#connections.add(connection);
    socket.on('close', () => {
      connection.stop();
      this.#connections.delete(connection);
    });
    socket.on('error', () => socket.terminate());
    void this.#check(connection);
  }

  changed(changes: Change[]): void {
    const now = Date.now();
    for (const connection of this.#connections) {
      const permissions = connection.session.permitted(now);
      connection.add(changes.filter(({ type }) => permissions?.includes(PERMISSIONS[type])));
    }
  }

  available(available: boolean): void {
    if (available !== this.#available) {
      this.#available = available;
      this.#connections.forEach((connection) => this.#sendStatus(connection));
    }
  }

  ended(session: Session): void {
    for (const connection of this.#connections) {
      if (connection.session === session) {
        connection.socket.close(SESSION_ENDED);
      }
    }
  }

  #beat(): void {
    for (const connection of this.#connections) {
      if (!connection.answered) {
        connection.socket.terminate();
        continue;
      }
      connection.answered = false;
      connection.socket.ping();
      void this.#check(connection);
    }
  }

  /** Renueva los permisos si caducaron, y le dice a la página si puede confiar en los avisos. */
  async #check(connection: Connection): Promise<void> {
    try {
      await this.#options.sessions.accessToken(connection.session);
    } catch (error) {
      if (error instanceof SessionEnded) {
        return; // onEnd ya cerró la conexión.
      }
    }
    this.#sendStatus(connection);
  }

  #sendStatus(connection: Connection): void {
    const live = this.#available && connection.session.permitted(Date.now()) !== null;
    connection.send({ type: 'status', live });
  }

  close(): void {
    clearInterval(this.#heartbeat);
    for (const { socket } of this.#connections) {
      socket.close(1001);
      setTimeout(() => socket.terminate(), 1000).unref(); // Por si nadie contesta.
    }
  }
}

class Connection {
  answered = true;
  readonly socket: WebSocket;
  readonly session: Session;
  readonly #batchMs: number;
  readonly #counters: Live['counters'];
  readonly #waiting = new Map<string, Change>();
  #timer: NodeJS.Timeout | null = null;

  constructor(socket: WebSocket, session: Session, batchMs: number, counters: Live['counters']) {
    this.socket = socket;
    this.session = session;
    this.#batchMs = batchMs;
    this.#counters = counters;
    socket.on('pong', () => (this.answered = true));
  }

  /** El primero sale enseguida; los que lleguen durante el segundo siguiente, juntos al final. */
  add(changes: Change[]): void {
    for (const change of changes) {
      this.#waiting.set(`${change.type} ${change.id ?? ''}`, change);
    }
    if (this.#timer === null) {
      this.#flush();
    }
  }

  #flush(): void {
    this.#timer = null;
    if (this.#waiting.size === 0) {
      return;
    }
    let changes = [...this.#waiting.values()];
    if (changes.length > MAX_CHANGES) {
      changes = [...new Set(changes.map(({ type }) => type))].map((type) => ({ type }));
    }
    this.#waiting.clear();
    this.send({ type: 'changes', changes });
    this.#timer = setTimeout(() => this.#flush(), this.#batchMs);
  }

  send(message: object): void {
    if (this.socket.readyState !== this.socket.OPEN) {
      return;
    }
    if (this.socket.bufferedAmount > MAX_BUFFERED_BYTES) {
      // No lee. Al reconectar lo consultará todo: guardarle avisos solo gastaría memoria.
      this.#counters.dropped++;
      this.socket.terminate();
      return;
    }
    this.#counters.delivered++;
    this.socket.send(JSON.stringify(message));
  }

  stop(): void {
    if (this.#timer) {
      clearTimeout(this.#timer);
    }
  }
}

function refuse(socket: Duplex, status: string): void {
  socket.end(`HTTP/1.1 ${status}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
}
