import { Component, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { failureLabel, label, OUTCOMES } from '../core/labels';
import { CONSUMER, type FailureDetail, type ReplayResult } from '../core/model';
import { query } from '../core/query';
import { Session } from '../core/session';
import { Badge } from '../ui/badge';
import { Decision } from '../ui/decision';
import { Freshness } from '../ui/freshness';
import { Time } from '../ui/time';

@Component({
  imports: [Badge, Decision, Freshness, RouterLink, Time],
  template: `
    <p class="back"><a routerLink="/failures">Fallos</a></p>
    <h1 tabindex="-1">Fallo <code>{{ id().slice(0, 8) }}</code></h1>
    <app-freshness [of]="detail" />
    <p role="status" class="result">{{ result() }}</p>
    @if (detail.data(); as view) {
      @let failure = view.failure;
      <p class="states"><app-badge [of]="badge(failure.state)" /></p>
      @if (operator && failure.state === 'OPEN') {
        <div class="actions">
          <button type="button" class="button" (click)="replaying.ask()">Reprocesar</button>
          <button type="button" class="button secondary" (click)="discarding.ask()">Descartar</button>
        </div>
      }
      <dl class="facts">
        <div><dt>Motivo</dt><dd class="text">{{ failure.reason }}</dd></div>
        <div><dt>Falló</dt><dd><app-time [at]="failure.failedAt" /></dd></div>
        <div><dt>Intentos</dt><dd>{{ failure.attempts }}</dd></div>
        @if (failure.outcome) {
          <div><dt>Resultado</dt><dd>{{ outcome(failure.outcome) }}</dd></div>
        }
        <div><dt>Evento</dt><dd><code>{{ failure.eventId ?? 'El mensaje no permite conocerlo' }}</code></dd></div>
        <div><dt>Correlación</dt><dd><code>{{ failure.correlationId ?? '—' }}</code></dd></div>
      </dl>
      <section aria-labelledby="where">
        <h2 id="where">Dónde mirar</h2>
        <ul>
          @if (trace(); as url) {
            <li><a [href]="url" target="_blank" rel="noopener">Traza en la que falló</a> (Grafana, otra pestaña)</li>
          } @else {
            <li>No se conoce la traza en la que falló.</li>
          }
          @if (session.can('incidents:read')) {
            <li><a routerLink="/incidents" [queryParams]="{ component: consumer }">Incidentes de {{ consumer }}</a></li>
          }
        </ul>
      </section>
      <section aria-labelledby="replays">
        <h2 id="replays">Reprocesos</h2>
        @if (view.replays.length > 0) {
          <ol class="history">
            @for (one of view.replays; track one.number) {
              <li><app-time [at]="one.requestedAt" /> <span>{{ one.requestedBy }} · {{ one.outcome ? outcome(one.outcome) : 'En curso' }}</span> <span class="small text">{{ one.reason }}</span></li>
            }
          </ol>
        } @else {
          <p class="quiet">Ninguno.</p>
        }
      </section>
      @if (view.payload !== null) {
        <section aria-labelledby="payload">
          <h2 id="payload">Mensaje original</h2>
          <pre tabindex="0" aria-labelledby="payload">{{ view.payload }}</pre>
        </section>
      } @else {
        <p class="quiet">El mensaje original solo lo ven los operadores.</p>
      }
      <app-decision #replaying title="Reprocesar" action="Reprocesar" description="Se volverá a procesar 1 evento. Si ya se aplicó, su efecto no se repite."
        [send]="replay" [current]="current()" [applicable]="failure.state === 'OPEN'" (done)="replayed($event)" (doubt)="doubt()" />
      <app-decision #discarding title="Descartar" action="Descartar" [danger]="true" description="Se descartará 1 evento, que nunca se procesará. No se puede deshacer."
        [send]="discard" [current]="current()" [applicable]="failure.state === 'OPEN'" (done)="done('Fallo descartado.')" (doubt)="doubt()" />
    }
  `,
})
export class FailurePage {
  readonly id = input.required<string>();
  protected readonly session = inject(Session);
  protected readonly operator = this.session.can('failures:operate');
  protected readonly consumer = CONSUMER;
  protected readonly badge = failureLabel;
  readonly #api = inject(Api);
  protected readonly detail = query<FailureDetail>({
    path: () => `/api/v1/failures/${encodeURIComponent(this.id())}`,
    types: ['failure'],
    id: () => this.id(),
  });
  protected readonly trace = computed(() => {
    const id = this.detail.data()?.traceId;
    return id ? traceUrl(this.session.grafanaUrl(), id) : null;
  });
  protected readonly result = signal('');
  readonly #doubtAt = signal(0);
  protected readonly current = computed(() => {
    const state = this.detail.data()?.failure.state;
    return state && (this.detail.updatedAt()?.getTime() ?? 0) > this.#doubtAt() ? label(failureLabel(state)).text.toLowerCase() : null;
  });

  protected readonly replay = (reason: string) =>
    this.#api.post<{ results: ReplayResult[] }>('/api/v1/failures/replays', { failureIds: [this.id()], reason });
  protected readonly discard = (reason: string) => this.#api.post(`/api/v1/failures/${this.id()}/discard`, { reason });

  protected replayed({ results }: { results: ReplayResult[] }): void {
    const [one] = results;
    this.done(
      one?.accepted
        ? 'Reproceso aceptado. El resultado aparecerá aquí.'
        : `No se reprocesó: el fallo ya estaba ${label(failureLabel(one?.state ?? '')).text.toLowerCase()}.`,
    );
  }

  protected done(message: string): void {
    this.result.set(message);
    this.detail.refresh();
  }

  protected doubt(): void {
    this.#doubtAt.set(Date.now());
    this.detail.refresh();
  }

  protected outcome(value: string): string {
    return OUTCOMES[value] ?? value;
  }
}

export function traceUrl(grafana: string, traceId: string): string {
  const tempo = { type: 'tempo', uid: 'tempo' };
  const panes = {
    a: {
      datasource: 'tempo',
      queries: [{ refId: 'A', datasource: tempo, queryType: 'traceql', query: traceId }],
      range: { from: 'now-24h', to: 'now' },
    },
  };
  return `${grafana}/explore?${new URLSearchParams({ schemaVersion: '1', orgId: '1', panes: JSON.stringify(panes) })}`;
}
