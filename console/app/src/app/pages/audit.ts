import { Component, inject, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ACTIONS } from '../core/labels';
import type { AuditEntry, Page } from '../core/model';
import { query } from '../core/query';
import { Session } from '../core/session';
import { withFilters } from '../ui/filter';
import { Freshness } from '../ui/freshness';
import { Pager } from '../ui/pager';
import { Time } from '../ui/time';

@Component({
  imports: [Freshness, Pager, RouterLink, Time],
  template: `
    <h1 tabindex="-1">Auditoría</h1>
    <p class="quiet">Cada decisión de una persona. No se puede modificar ni borrar. Se actualiza cada minuto.</p>
    @if (failureId() || incidentId()) {
      <p>Solo sobre <code>{{ failureId() ?? incidentId() }}</code>. <a routerLink="/audit">Ver todo</a></p>
    }
    <app-freshness [of]="entries" />
    @if (entries.data(); as page) {
      @if (page.items.length > 0) {
        <div class="table" role="region" aria-label="Decisiones" tabindex="0">
          <table>
            <thead><tr><th scope="col">Cuándo</th><th scope="col">Quién</th><th scope="col">Qué</th><th scope="col">Sobre</th><th scope="col">Motivo</th></tr></thead>
            <tbody>
              @for (entry of page.items; track entry.id) {
                <tr>
                  <td><app-time [at]="entry.occurredAt" /></td>
                  <td>{{ entry.operatorName }}</td>
                  <td>{{ actions[entry.action] ?? entry.action }}</td>
                  <td><a routerLink="/audit" [queryParams]="entry.failureId ? { failureId: entry.failureId } : { incidentId: entry.incidentId }"
                    [attr.aria-label]="'Todo sobre ' + (entry.failureId ?? entry.incidentId)"><code>{{ (entry.failureId ?? entry.incidentId ?? '').slice(0, 8) }}</code></a></td>
                  <td class="long">{{ entry.reason ?? '—' }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      } @else {
        <p class="quiet">Ninguna decisión registrada.</p>
      }
      <app-pager [before]="before()" [next]="page.next" />
    }
  `,
})
export class Audit {
  readonly failureId = input<string>();
  readonly incidentId = input<string>();
  readonly before = input<string>();
  protected readonly session = inject(Session);
  protected readonly actions = ACTIONS;
  protected readonly entries = query<Page<AuditEntry>>({
    path: () => withFilters('/api/v1/audit', { failureId: this.failureId(), incidentId: this.incidentId(), before: this.before() }),
    types: [], // Quien solo audita no recibe avisos de incidentes ni de fallos.
  });
}
