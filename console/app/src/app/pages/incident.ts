import { Component, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Api, ApiError } from '../core/api';
import { explain, HISTORY, label } from '../core/labels';
import { CONSUMER, type Incident, type IncidentDetail } from '../core/model';
import { query } from '../core/query';
import { Session } from '../core/session';
import { Badge } from '../ui/badge';
import { Decision } from '../ui/decision';
import { Freshness } from '../ui/freshness';
import { DurationPipe, Time } from '../ui/time';

@Component({
  imports: [Badge, Decision, DurationPipe, Freshness, RouterLink, Time],
  templateUrl: './incident.html',
})
export class IncidentPage {
  readonly id = input.required<string>();
  protected readonly session = inject(Session);
  protected readonly history = HISTORY;
  protected readonly consumer = CONSUMER;
  readonly #api = inject(Api);
  protected readonly detail = query<IncidentDetail>({
    path: () => `/api/v1/incidents/${encodeURIComponent(this.id())}`,
    types: ['incident'], // También los de otros: puede cambiar el posible origen.
  });
  protected readonly state = computed(() => this.detail.data()?.incident.state);
  protected readonly attending = signal(false);
  protected readonly problem = signal<ApiError | null>(null);
  protected readonly result = signal('');
  readonly #doubtAt = signal(0);
  protected readonly current = computed(() => {
    const state = this.state();
    return state && (this.detail.updatedAt()?.getTime() ?? 0) > this.#doubtAt() ? label(state).text.toLowerCase() : null;
  });

  protected readonly close = (cause: string) => this.#api.post<Incident>(`/api/v1/incidents/${this.id()}/close`, { cause });

  protected async acknowledge(): Promise<void> {
    this.attending.set(true);
    this.problem.set(null);
    this.result.set('');
    try {
      await this.#api.post(`/api/v1/incidents/${this.id()}/acknowledge`);
      this.result.set('Te has hecho cargo de este incidente.');
    } catch (error) {
      this.problem.set(error as ApiError);
    } finally {
      this.attending.set(false);
      this.detail.refresh();
    }
  }

  protected closed(): void {
    this.result.set('Incidente cerrado.');
    this.detail.refresh();
  }

  protected doubt(): void {
    this.#doubtAt.set(Date.now());
    this.detail.refresh();
  }

  protected explain(error: ApiError): string {
    if (error.uncertain) {
      return 'No se sabe si se aplicó: la respuesta no llegó. Abajo está el estado actual.';
    }
    return error.status === 409 ? 'Alguien o algo lo cambió antes que tú. Abajo está el estado actual.' : explain(error);
  }
}
