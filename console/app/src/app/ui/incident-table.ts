import { Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import type { Incident } from '../core/model';
import { Badge } from './badge';
import { Time } from './time';

@Component({
  selector: 'app-incident-table',
  imports: [Badge, RouterLink, Time],
  template: `
    <div class="table" role="region" aria-label="Incidentes" tabindex="0">
      <table>
        <thead>
          <tr><th scope="col">Componente</th><th scope="col">Estado</th><th scope="col">Gravedad</th><th scope="col">Empezó</th><th scope="col">Responsable</th><th scope="col">Causa</th></tr>
        </thead>
        <tbody>
          @for (incident of incidents(); track incident.id) {
            <tr>
              <th scope="row"><a [routerLink]="['/incidents', incident.id]">{{ incident.component }}</a></th>
              <td><app-badge [of]="incident.state" /></td>
              <td><app-badge [of]="incident.severity" /></td>
              <td><app-time [at]="incident.startedAt" /></td>
              <td>{{ incident.assignee?.name ?? '—' }}</td>
              <td class="long">{{ incident.cause ?? (incident.state === 'CLOSED' ? 'Sin registrar' : '—') }}</td>
            </tr>
          }
        </tbody>
      </table>
    </div>
  `,
})
export class IncidentTable {
  readonly incidents = input.required<Incident[]>();
}
