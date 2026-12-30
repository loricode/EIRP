import amqp from 'amqplib';
import type { Config } from './config.ts';

export const TYPES = ['incident', 'failure', 'component'] as const;
export interface Change {
  type: (typeof TYPES)[number];
  /** Ausente: puede haber cambiado cualquiera de ese tipo. */
  id?: string;
}

export interface Listener {
  changed(changes: Change[]): void;
  /** Falso mientras no pueden llegar avisos. */
  available(available: boolean): void;
}

const EXCHANGE = 'operations.changes';
const MAX_WAITING = 1000;
/** Con la mensajería colgada, la conexión se da por perdida tras dos de estos intervalos. */
const HEARTBEAT_SECONDS = 5;

/** Escucha los avisos y se reconecta siempre. Cada servidor tiene su propia cola, que desaparece con él. */
export function listen(rabbit: Config['rabbit'], listener: Listener, log: (message: string) => void): () => void {
  let stopped = false;
  let connection: Awaited<ReturnType<typeof amqp.connect>> | null = null;
  let retry: NodeJS.Timeout | undefined;
  let wasAvailable: boolean | null = null;

  const report = (available: boolean, reason = '') => {
    if (available !== wasAvailable) {
      log(available ? 'Receiving changes' : `Changes are not arriving: ${reason}`);
    }
    wasAvailable = available;
    listener.available(available);
  };
  const lost = (reason: string) => {
    if (stopped || retry) {
      return;
    }
    const old = connection;
    connection = null;
    old?.close().catch(() => {});
    report(false, reason);
    retry = setTimeout(connect, 1000 + Math.random() * 2000);
  };
  const connect = async () => {
    retry = undefined;
    try {
      const opened = await amqp.connect(
        { protocol: 'amqp', ...rabbit, heartbeat: HEARTBEAT_SECONDS },
        { timeout: 3000 },
      );
      if (stopped) {
        await opened.close();
        return;
      }
      connection = opened;
      // Una conexión ya sustituida también termina de cerrarse, y entonces no importa.
      const broken = (reason: string) => connection === opened && lost(reason);
      opened.on('error', (error: Error) => broken(error.message));
      opened.on('close', () => broken('connection closed'));
      const channel = await opened.createChannel();
      channel.on('error', (error: Error) => broken(error.message));
      await channel.assertExchange(EXCHANGE, 'fanout', { durable: true });
      const { queue } = await channel.assertQueue('', {
        exclusive: true,
        autoDelete: true,
        durable: false,
        arguments: { 'x-max-length': MAX_WAITING },
      });
      await channel.bindQueue(queue, EXCHANGE, '');
      await channel.consume(
        queue,
        (message) => (message === null ? broken('queue deleted') : listener.changed(read(message.content))),
        { noAck: true },
      );
      if (connection === opened) {
        report(true);
      }
    } catch (error) {
      lost(error instanceof Error ? error.message : String(error));
    }
  };
  report(false, 'starting');
  void connect();
  return () => {
    stopped = true;
    clearTimeout(retry);
    connection?.close().catch(() => {});
  };
}

/** Un mensaje que no se entiende no debe impedir los siguientes. */
export function read(content: Buffer): Change[] {
  try {
    const { changes } = JSON.parse(content.toString()) as { changes?: unknown };
    return Array.isArray(changes)
      ? changes.flatMap((change: { type?: unknown; id?: unknown }) => {
          const type = TYPES.find((known) => known === change?.type);
          return type && typeof change.id === 'string' ? [{ type, id: change.id }] : [];
        })
      : [];
  } catch {
    return [];
  }
}
