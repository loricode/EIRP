import { TestBed } from '@angular/core/testing';
import { Live, SILENCE_MS, type Change } from './live';
import { Session } from './session';

class FakeSocket {
  static all: FakeSocket[] = [];
  onmessage: ((event: { data: string }) => void) | null = null;
  onclose: ((event: { code: number }) => void) | null = null;
  close = vi.fn();
  constructor(readonly url: string) {
    FakeSocket.all.push(this);
  }
  receive(message: object): void {
    this.onmessage?.({ data: JSON.stringify(message) });
  }
}

describe('Live', () => {
  const expired = vi.fn();
  let live: Live;
  const last = () => FakeSocket.all.at(-1)!;

  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal('WebSocket', FakeSocket);
    FakeSocket.all = [];
    expired.mockClear();
    TestBed.configureTestingModule({ providers: [{ provide: Session, useValue: { expired } }] });
    live = TestBed.inject(Live);
    live.start();
  });
  afterEach(() => {
    live.stop();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('conectado no basta: solo funciona si también hay mensajería detrás', () => {
    expect(live.working()).toBe(false);
    last().receive({ type: 'status', live: true });
    expect(live.working()).toBe(true);
    last().receive({ type: 'status', live: false });
    expect(live.working()).toBe(false);
  });

  it('entrega los cambios', () => {
    const seen: Change[] = [];
    live.changes.subscribe((changes) => seen.push(...changes));
    last().receive({ type: 'changes', changes: [{ type: 'failure', id: 'f1' }] });
    expect(seen).toEqual([{ type: 'failure', id: 'f1' }]);
  });

  it('una conexión que calla está rota aunque no se cierre', () => {
    last().receive({ type: 'status', live: true });
    vi.advanceTimersByTime(SILENCE_MS - 1);
    expect(live.working()).toBe(true);
    vi.advanceTimersByTime(1);
    expect(live.working()).toBe(false);
    expect(last().close).toHaveBeenCalled();
    vi.advanceTimersByTime(1_000);
    expect(FakeSocket.all.length).toBe(2);
  });

  it('cada consola espera un tiempo distinto, cada vez mayor y con un máximo', () => {
    const random = vi.spyOn(Math, 'random');
    const delays: number[] = [];
    for (const value of [0, 1, 0, 1, 1, 1, 1]) {
      random.mockReturnValue(value);
      const before = FakeSocket.all.length;
      last().onclose?.({ code: 1006 });
      let waited = 0;
      while (FakeSocket.all.length === before) {
        vi.advanceTimersByTime(100);
        waited += 100;
      }
      delays.push(waited);
    }
    expect(delays).toEqual([500, 2_000, 2_000, 8_000, 16_000, 30_000, 30_000]);
    random.mockRestore();
  });

  it('si terminó la sesión no insiste', () => {
    last().onclose?.({ code: 4401 });
    vi.advanceTimersByTime(60_000);
    expect(expired).toHaveBeenCalledOnce();
    expect(FakeSocket.all.length).toBe(1);
  });
});
