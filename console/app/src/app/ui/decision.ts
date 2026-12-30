import { ChangeDetectorRef, Component, computed, ElementRef, inject, input, output, signal, viewChild } from '@angular/core';
import { ApiError } from '../core/api';
import { explain } from '../core/labels';

const MAX_LENGTH = 500;

/**
 * Pide un motivo y confirma antes de una decisión. Si algo va mal conserva el texto, y nunca envía por su cuenta
 * dos veces: cuando no se sabe si se aplicó, primero hay que ver el estado actual.
 */
@Component({
  selector: 'app-decision',
  template: `
    <dialog #dialog aria-labelledby="decision-title" (cancel)="cancelled($event)" (close)="closed()">
      @if (open()) {
        <form (submit)="$event.preventDefault(); submit()">
          <h2 id="decision-title">{{ title() }}</h2>
          <p>{{ description() }}</p>
          <label for="decision-text">{{ field() }}</label>
          <textarea id="decision-text" rows="3" [attr.maxlength]="max" [value]="text()" [disabled]="sending()"
            [attr.aria-invalid]="missing()" aria-describedby="decision-help" (input)="write($event)"></textarea>
          <p id="decision-help" class="small" [class.error]="missing()">
            {{ missing() ? 'Es obligatorio.' : 'Quedará en la auditoría.' }} {{ text().length }} de {{ max }}.
          </p>
          <div role="alert">
            @if (failure(); as failed) {
              <div class="note" [class.warn]="failed.uncertain" [class.bad]="!failed.uncertain">
                @if (failed.uncertain) {
                  <p><strong>No se sabe si se aplicó.</strong> La respuesta no llegó. No se ha repetido el envío.</p>
                } @else if (failed.status === 409) {
                  <p><strong>No se aplicó.</strong> Alguien o algo lo cambió antes que tú.</p>
                } @else {
                  <p><strong>No se aplicó.</strong> {{ reason() }}</p>
                }
                @if (failed.uncertain || failed.status === 409) {
                  <p>{{ current() ? 'Estado actual: ' + current() + '.' : 'Consultando el estado actual…' }}</p>
                }
                @if (failed.correlationId) {
                  <p class="small">Identificador para buscar la petición: <code>{{ failed.correlationId }}</code></p>
                }
              </div>
            }
          </div>
          <div class="actions">
            <button type="submit" class="button" [class.danger]="danger()" [disabled]="sending() || blocked()">
              {{ sending() ? 'Enviando…' : action() }}
            </button>
            <button type="button" class="button secondary" [disabled]="sending()" (click)="dialog.close()">
              {{ failure() ? 'Cerrar' : 'Cancelar' }}
            </button>
          </div>
        </form>
      }
    </dialog>
  `,
})
export class Decision<T = unknown> {
  readonly title = input.required<string>();
  readonly description = input.required<string>();
  readonly field = input('Motivo');
  readonly action = input.required<string>();
  readonly danger = input(false);
  readonly send = input.required<(text: string) => Promise<T>>();
  /** Estado actual de aquello sobre lo que se decide; nulo mientras no se conoce uno posterior al fallo. */
  readonly current = input<string | null>(null);
  /** Falso cuando, en su estado actual, la decisión ya no tiene sentido. */
  readonly applicable = input(true);
  readonly done = output<T>();
  /** Hay que consultar de nuevo: lo que se veía no era lo actual, o no se sabe. */
  readonly doubt = output<void>();

  readonly #view = inject(ChangeDetectorRef);
  protected readonly max = MAX_LENGTH;
  protected readonly open = signal(false);
  protected readonly text = signal('');
  protected readonly sending = signal(false);
  protected readonly missing = signal(false);
  protected readonly failure = signal<ApiError | null>(null);
  protected readonly reason = computed(() => explain(this.failure()!));
  protected readonly blocked = computed(() => {
    const failure = this.failure();
    return !this.applicable() || (failure !== null && (failure.uncertain || failure.status === 409) && this.current() === null);
  });
  private readonly modal = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');

  ask(): void {
    this.failure.set(null);
    this.missing.set(false);
    this.open.set(true);
    this.#view.detectChanges(); // Al mostrarse, el foco va al primer campo: ya tiene que existir.
    this.modal().nativeElement.showModal();
  }

  protected write(event: Event): void {
    this.text.set((event.target as HTMLTextAreaElement).value);
    this.missing.set(false);
  }

  protected async submit(): Promise<void> {
    if (this.sending() || this.blocked()) {
      return;
    }
    if (this.text().trim() === '') {
      this.missing.set(true);
      this.modal().nativeElement.querySelector('textarea')?.focus();
      return;
    }
    this.sending.set(true);
    this.failure.set(null);
    try {
      const result = await this.send()(this.text().trim());
      this.text.set('');
      this.modal().nativeElement.close();
      this.done.emit(result);
    } catch (error) {
      const failure = error instanceof ApiError ? error : new ApiError(0, null, null, 0, null);
      this.failure.set(failure);
      if (failure.uncertain || failure.status === 409) {
        this.doubt.emit();
      }
    } finally {
      this.sending.set(false);
    }
  }

  /** Escape no cierra mientras se envía. Como expresión en la plantilla, un `false` cancelaría siempre el evento. */
  protected cancelled(event: Event): void {
    if (this.sending()) {
      event.preventDefault();
    }
  }

  protected closed(): void {
    if (this.modal().nativeElement.open) {
      return; // El aviso llega con retraso: ya se ha vuelto a abrir.
    }
    this.open.set(false);
    setTimeout(keepFocus);
  }
}

/**
 * Al cerrar, el navegador devuelve el foco al botón que abrió el cuadro. Ese botón suele desaparecer cuando llega el
 * estado nuevo, y quien usa el teclado perdería su sitio: entonces, el foco pasa al título.
 */
function keepFocus(): void {
  const button = document.activeElement;
  const main = document.querySelector('main');
  const lost = () => !button?.isConnected || button === document.body || button.matches(':disabled');
  const rescue = () => {
    if (document.activeElement === button && !lost()) {
      return;
    }
    observer.disconnect();
    if (lost() && (document.activeElement === document.body || document.activeElement === button)) {
      main?.querySelector<HTMLElement>('h1')?.focus();
    }
  };
  const observer = new MutationObserver(rescue);
  if (main) {
    observer.observe(main, { childList: true, subtree: true, attributeFilter: ['disabled'] });
  }
  rescue();
}
