import { Component, computed, inject, input, signal, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api } from '../core/api';
import { failureLabel, label } from '../core/labels';
import type { Failure, Page, ReplayResult } from '../core/model';
import { query } from '../core/query';
import { Session } from '../core/session';
import { Badge } from '../ui/badge';
import { Decision } from '../ui/decision';
import { StateFilter, withFilters } from '../ui/filter';
import { Freshness } from '../ui/freshness';
import { Pager } from '../ui/pager';
import { Time } from '../ui/time';

@Component({
  imports: [Badge, Decision, Freshness, Pager, RouterLink, StateFilter, Time],
  template: `
    <h1 tabindex="-1">Fallos</h1>
    <div class="filters"><app-state-filter [state]="state()" [options]="states" /></div>
    <app-freshness [of]="failures" />
    <div role="status">
      @if (results(); as answers) {
        <div class="note" [class.warn]="rejected() > 0">
          <p><strong>{{ answers.length - rejected() }} de {{ answers.length }} reprocesos aceptados.</strong></p>
          @if (rejected() > 0) {
            <ul>
              @for (one of answers; track one.failureId) {
                <li><a [routerLink]="['/failures', one.failureId]">{{ one.failureId.slice(0, 8) }}</a>:
                  {{ one.accepted ? 'aceptado' : one.state ? 'rechazado, ya estaba ' + name(one.state) : 'rechazado, no existe' }}</li>
              }
            </ul>
          }
        </div>
      }
    </div>
    @if (failures.data(); as page) {
      @if (operator() && page.items.length > 0) {
        <div class="actions sticky">
          <button type="button" class="button" [disabled]="selected().size === 0" (click)="askReplay()">Reprocesar los seleccionados</button>
          <p aria-live="polite">{{ selected().size }} de 100 como máximo</p>
          @if (selected().size > 0) {
            <button type="button" class="plain" (click)="selected.set(empty)">Quitar la selección</button>
          }
        </div>
      }
      @if (page.items.length > 0) {
        <div class="table" role="region" aria-label="Fallos" tabindex="0">
          <table>
            <thead>
              <tr>
                @if (operator()) {
                  <td><input type="checkbox" aria-label="Seleccionar todos los pendientes de esta página" [checked]="allSelected()" [disabled]="open().length === 0" (change)="toggleAll()"></td>
                }
                <th scope="col">Fallo</th><th scope="col">Estado</th><th scope="col">Falló</th><th scope="col">Motivo</th><th scope="col">Intentos</th><th scope="col">Reprocesos</th>
              </tr>
            </thead>
            <tbody>
              @for (failure of page.items; track failure.id) {
                <tr>
                  @if (operator()) {
                    <td><input type="checkbox" [attr.aria-label]="'Seleccionar ' + failure.id.slice(0, 8)" [checked]="selected().has(failure.id)"
                      [disabled]="failure.state !== 'OPEN' && !selected().has(failure.id)" (change)="toggle(failure.id)"></td>
                  }
                  <th scope="row"><a [routerLink]="['/failures', failure.id]"><code>{{ failure.id.slice(0, 8) }}</code></a></th>
                  <td><app-badge [of]="badge(failure.state)" /></td>
                  <td><app-time [at]="failure.failedAt" /></td>
                  <td class="long">{{ failure.reason }}</td>
                  <td class="number">{{ failure.attempts }}</td>
                  <td class="number">{{ failure.replay }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      } @else {
        <p class="quiet">Ningún fallo con esos filtros.</p>
      }
      <app-pager [before]="before()" [next]="page.next" />
    }
    <app-decision #decision title="Reprocesar" action="Reprocesar"
      [description]="'Se volverán a procesar ' + chosen().length + (chosen().length === 1 ? ' evento' : ' eventos') + '. Si alguno ya se aplicó, su efecto no se repite.'"
      [send]="replay" [current]="current()" (done)="replayed($event)" (doubt)="doubt()" />
  `,
})
export class Failures {
  readonly state = input<string>();
  readonly before = input<string>();
  protected readonly badge = failureLabel;
  protected readonly empty: ReadonlySet<string> = new Set();
  protected readonly states = ['OPEN', 'REPLAY_REQUESTED', 'REPLAYING', 'RESOLVED', 'DISCARDED'].map((value) => ({
    value,
    label: failureLabel(value),
  }));
  readonly #api = inject(Api);
  protected readonly operator = signal(inject(Session).can('failures:operate'));
  protected readonly failures = query<Page<Failure>>({
    path: () => withFilters('/api/v1/failures', { state: this.state(), before: this.before() }),
    types: ['failure'],
  });
  protected readonly open = computed(() => this.failures.data()?.items.filter(({ state }) => state === 'OPEN') ?? []);
  /** Por identificador: actualizar la lista no la altera. */
  protected readonly selected = signal(this.empty);
  protected readonly allSelected = computed(() => this.open().length > 0 && this.open().every(({ id }) => this.selected().has(id)));
  /** Lo que se confirma es lo que se veía al abrir el cuadro, aunque la lista cambie detrás. */
  protected readonly chosen = signal<string[]>([]);
  protected readonly results = signal<ReplayResult[] | null>(null);
  protected readonly rejected = computed(() => this.results()?.filter(({ accepted }) => !accepted).length ?? 0);
  readonly #doubtAt = signal(0);
  protected readonly current = computed(() => {
    if ((this.failures.updatedAt()?.getTime() ?? 0) <= this.#doubtAt()) {
      return null;
    }
    const pending = this.open().filter(({ id }) => this.chosen().includes(id)).length;
    return `${pending} de ${this.chosen().length} siguen pendientes en esta página`;
  });
  protected readonly decision = viewChild.required<Decision<{ results: ReplayResult[] }>>('decision');

  protected readonly replay = (reason: string) =>
    this.#api.post<{ results: ReplayResult[] }>('/api/v1/failures/replays', { failureIds: this.chosen(), reason });

  protected askReplay(): void {
    this.chosen.set([...this.selected()].slice(0, 100));
    this.results.set(null);
    this.decision().ask();
  }

  protected replayed({ results }: { results: ReplayResult[] }): void {
    this.results.set(results);
    this.selected.set(this.empty);
    this.failures.refresh();
  }

  protected doubt(): void {
    this.#doubtAt.set(Date.now());
    this.failures.refresh();
  }

  protected toggle(id: string): void {
    this.selected.update((before) => {
      const after = new Set(before);
      if (!after.delete(id) && after.size < 100) {
        after.add(id);
      }
      return after;
    });
  }

  protected toggleAll(): void {
    this.selected.set(this.allSelected() ? this.empty : new Set([...this.selected(), ...this.open().map(({ id }) => id)].slice(0, 100)));
  }

  protected name(state: string): string {
    return label(failureLabel(state)).text.toLowerCase();
  }
}
