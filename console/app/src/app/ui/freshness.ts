import { DatePipe } from '@angular/common';
import { Component, computed, input } from '@angular/core';
import { explain } from '../core/labels';
import type { Query } from '../core/query';

/** Dice si lo que se ve está al día. Sin datos muestra por qué: nunca se confunde con una lista vacía. */
@Component({
  selector: 'app-freshness',
  imports: [DatePipe],
  template: `
    @if (of().error(); as error) {
      <div class="note" [class.bad]="!hasData()" [class.warn]="hasData()" role="status">
        <p>
          @if (hasData()) {
            <strong>Datos no actualizados.</strong> Son de las {{ of().updatedAt() | date: 'HH:mm:ss' }}.
          } @else {
            <strong>No se pudo consultar.</strong>
          }
          {{ message() }}
          @if (of().retryAt(); as at) {
            Se reintentará a las {{ at | date: 'HH:mm:ss' }}.
          }
        </p>
        @if (error.correlationId) {
          <p class="small">Identificador para buscar la petición: <code>{{ error.correlationId }}</code></p>
        }
      </div>
    } @else if (!hasData()) {
      <p class="quiet">Consultando…</p>
    }
  `,
})
export class Freshness {
  readonly of = input.required<Query<unknown>>();
  protected readonly hasData = computed(() => this.of().data() !== undefined);
  protected readonly message = computed(() => {
    const error = this.of().error();
    return error ? explain(error) : '';
  });
}
