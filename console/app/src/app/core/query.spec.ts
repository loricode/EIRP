import { ApiError } from './api';
import { Refresher } from './query';

const failed = (retryAfterMs = 0) => new ApiError(503, null, null, retryAfterMs, null);

describe('Refresher', () => {
  let answer: ApiError | 0;
  let working: boolean;
  let load: ReturnType<typeof vi.fn<() => Promise<ApiError | 0>>>;
  let refresher: Refresher;
  const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);

  beforeEach(async () => {
    vi.useFakeTimers();
    answer = 0;
    working = true;
    load = vi.fn(async () => answer);
    refresher = new Refresher(load, () => working);
    refresher.request();
    await pass(0);
    load.mockClear();
  });
  afterEach(() => {
    refresher.stop();
    vi.useRealTimers();
  });

  it('consulta cada minuto con avisos y cada 10 s sin ellos', async () => {
    await pass(59_000);
    expect(load).toHaveBeenCalledTimes(0);
    await pass(1_000);
    expect(load).toHaveBeenCalledTimes(1);

    working = false;
    refresher.request();
    await pass(1_000);
    load.mockClear();
    await pass(30_000);
    expect(load).toHaveBeenCalledTimes(3);
  });

  it('190 avisos en 3,8 s son como máximo una consulta por segundo, y la última es posterior al último', async () => {
    for (let i = 0; i < 190; i++) {
      refresher.request();
      await pass(20);
    }
    const during = load.mock.calls.length;
    expect(during).toBeLessThanOrEqual(5);
    await pass(1_000);
    expect(load.mock.calls.length).toBe(during + 1);
  });

  it('un aviso durante una consulta provoca otra: la primera pudo leer antes del cambio', async () => {
    let finish!: (value: 0) => void;
    load.mockImplementationOnce(() => new Promise((resolve) => (finish = resolve)));
    refresher.request();
    await pass(1_000);
    refresher.request();
    refresher.request();
    await pass(5_000);
    expect(load, 'nunca dos a la vez').toHaveBeenCalledTimes(1);
    finish(0);
    await pass(0);
    expect(load).toHaveBeenCalledTimes(2);
  });

  it('tras un fallo espera cada vez más, hasta 15 s', async () => {
    answer = failed();
    refresher.request();
    await pass(1_000);
    const waits: number[] = [];
    for (let i = 0; i < 5; i++) {
      const before = load.mock.calls.length;
      let waited = 0;
      while (load.mock.calls.length === before) {
        await pass(500);
        waited += 500;
      }
      waits.push(waited);
    }
    expect(waits).toEqual([2_000, 4_000, 8_000, 15_000, 15_000]);
  });

  it('respeta Retry-After aunque lleguen avisos', async () => {
    answer = failed(20_000);
    refresher.request();
    await pass(1_000);
    load.mockClear();
    refresher.request();
    await pass(19_000);
    expect(load).not.toHaveBeenCalled();
    await pass(1_000);
    expect(load).toHaveBeenCalledTimes(1);
  });

  it('detenido no consulta más', async () => {
    refresher.stop();
    refresher.request();
    await pass(120_000);
    expect(load).not.toHaveBeenCalled();
  });
});
