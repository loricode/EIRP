import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed, type ComponentFixture } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Subject } from 'rxjs';
import { Live, type Change } from '../core/live';
import type { Failure } from '../core/model';
import { Session } from '../core/session';
import { Failures } from './failures';

const failure = (id: string, state: Failure['state'] = 'OPEN', reason = 'x'): Failure => ({
  id, state, reason, eventId: null, correlationId: null, replay: 0, attempts: 4, outcome: null,
  failedAt: '2026-12-30T10:00:00Z', updatedAt: '2026-12-30T10:00:00Z',
});

describe('Failures', () => {
  let fixture: ComponentFixture<Failures>;
  let server: HttpTestingController;
  const changes = new Subject<Change[]>();
  let permissions: string[];
  const page = () => fixture.nativeElement as HTMLElement;
  const boxes = () => [...page().querySelectorAll<HTMLInputElement>('tbody input')];

  const answer = async (items: Failure[]) => {
    await vi.waitFor(() => server.expectOne(({ url }) => url.startsWith('/api/v1/failures?')).flush({ items, next: null }));
    await vi.waitFor(() => expect(page().textContent).toContain(items[0]!.id));
  };
  const open = async (items: Failure[]) => {
    fixture = TestBed.createComponent(Failures);
    fixture.detectChanges();
    await answer(items);
  };

  beforeEach(() => {
    permissions = ['failures:read', 'failures:operate'];
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: Live, useValue: { changes, working: signal(true) } },
        { provide: Session, useValue: { can: (one: string) => permissions.includes(one), expired: () => {} } },
      ],
    });
    server = TestBed.inject(HttpTestingController);
  });

  it('un aviso actualiza la lista sin perder la selección', async () => {
    await open([failure('aaaaaaaa'), failure('bbbbbbbb')]);
    boxes()[1]!.click();
    await fixture.whenStable();
    changes.next([{ type: 'incident', id: 'otro' }]);
    changes.next([{ type: 'failure', id: 'cccccccc' }]);
    await vi.waitFor(() => server.expectOne(() => true).flush({ items: [failure('cccccccc'), failure('aaaaaaaa'), failure('bbbbbbbb')], next: null }), 3_000);
    await vi.waitFor(() => expect(page().textContent).toContain('cccccccc'));
    expect(boxes().map(({ checked }) => checked)).toEqual([false, false, true]);
  });

  it('quien solo consulta no ve acciones', async () => {
    permissions = ['failures:read'];
    await open([failure('aaaaaaaa')]);
    expect(boxes()).toEqual([]);
    expect(page().textContent).not.toContain('Reprocesar los');
  });

  it('solo se seleccionan los pendientes', async () => {
    await open([failure('aaaaaaaa', 'RESOLVED'), failure('bbbbbbbb')]);
    expect(boxes().map(({ disabled }) => disabled)).toEqual([true, false]);
  });

  it('un motivo con código se muestra como texto', async () => {
    await open([failure('aaaaaaaa', 'OPEN', '<img src=x onerror=alert(1)>')]);
    expect(page().querySelector('td img')).toBeNull();
    expect(page().textContent).toContain('<img src=x');
  });

  it('un fallo de la consulta no parece una lista vacía', async () => {
    fixture = TestBed.createComponent(Failures);
    fixture.detectChanges();
    await vi.waitFor(() => server.expectOne(() => true).flush(null, { status: 503, statusText: 'x' }));
    await vi.waitFor(() => expect(page().textContent).toContain('Se reintentará'));
    expect(page().textContent).toContain('No se pudo consultar');
    expect(page().textContent).not.toContain('Ningún fallo');
  });
});
