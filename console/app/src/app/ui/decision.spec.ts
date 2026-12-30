import { provideZonelessChangeDetection } from '@angular/core';
import { TestBed, type ComponentFixture } from '@angular/core/testing';
import { ApiError } from '../core/api';
import { Decision } from './decision';

describe('Decision', () => {
  let fixture: ComponentFixture<Decision>;
  let send: ReturnType<typeof vi.fn<(text: string) => Promise<unknown>>>;
  const element = <T extends Element>(selector: string) => (fixture.nativeElement as HTMLElement).querySelector<T>(selector)!;
  const write = (text: string) => {
    element<HTMLTextAreaElement>('textarea').value = text;
    element('textarea').dispatchEvent(new Event('input'));
  };
  const submit = async () => {
    element('form').dispatchEvent(new Event('submit', { cancelable: true }));
    await fixture.whenStable();
  };

  beforeEach(async () => {
    // jsdom no implementa <dialog>. El foco y la tecla Escape se prueban en un navegador real.
    HTMLDialogElement.prototype.showModal = function () {
      expect(this.querySelector('textarea'), 'sin campo no recibiría el foco').not.toBeNull();
      this.open = true;
    };
    HTMLDialogElement.prototype.close = function () { this.open = false; this.dispatchEvent(new Event('close')); };
    TestBed.configureTestingModule({ providers: [provideZonelessChangeDetection()] });
    send = vi.fn(async () => 'ok');
    fixture = TestBed.createComponent(Decision);
    for (const [name, value] of Object.entries({ title: 'Descartar', description: '1 evento', action: 'Descartar', send })) {
      fixture.componentRef.setInput(name, value);
    }
    await fixture.whenStable();
    fixture.componentInstance.ask();
    await fixture.whenStable();
  });

  it('exige un motivo', async () => {
    write('   ');
    await submit();
    expect(send).not.toHaveBeenCalled();
    expect(element('#decision-help').textContent).toContain('obligatorio');
    write('  motivo ');
    await submit();
    expect(send).toHaveBeenCalledExactlyOnceWith('motivo');
    expect(element<HTMLDialogElement>('dialog').open).toBe(false);
  });

  it('Escape cierra, salvo mientras se envía', async () => {
    const escape = () => element('dialog').dispatchEvent(new Event('cancel', { cancelable: true }));
    expect(escape()).toBe(true);
    let finish = (_: unknown) => {};
    send.mockReturnValue(new Promise((resolve) => (finish = resolve)));
    write('motivo');
    element('form').dispatchEvent(new Event('submit', { cancelable: true }));
    expect(escape()).toBe(false);
    finish('ok');
  });

  it('dos pulsaciones son un solo envío', async () => {
    let finish!: (value: unknown) => void;
    send.mockImplementation(() => new Promise((resolve) => (finish = resolve)));
    write('motivo');
    await submit();
    await submit();
    expect(send).toHaveBeenCalledOnce();
    expect(element<HTMLButtonElement>('button[type=submit]').disabled).toBe(true);
    finish('ok');
  });

  it('si otro se adelantó conserva el texto y muestra el estado actual', async () => {
    send.mockRejectedValue(new ApiError(409, null, 'corr-1', 0, null));
    const doubt = vi.fn();
    fixture.componentInstance.doubt.subscribe(doubt);
    write('mi motivo');
    await submit();
    expect(doubt).toHaveBeenCalledOnce();
    expect(element<HTMLTextAreaElement>('textarea').value).toBe('mi motivo');
    expect(element('.note').textContent).toContain('corr-1');
    expect(element<HTMLButtonElement>('button[type=submit]').disabled, 'aún no se conoce').toBe(true);

    fixture.componentRef.setInput('current', 'descartado');
    fixture.componentRef.setInput('applicable', false);
    await fixture.whenStable();
    expect(element('.note').textContent).toContain('descartado');
    expect(element<HTMLButtonElement>('button[type=submit]').disabled, 'ya no tiene sentido').toBe(true);
  });

  it('si no se sabe si se aplicó, no repite: espera a conocer el estado', async () => {
    send.mockRejectedValue(new ApiError(504, 'timeout', null, 0, null));
    write('motivo');
    await submit();
    expect(element('.note').textContent).toContain('No se sabe si se aplicó');
    await submit();
    expect(send).toHaveBeenCalledOnce();
    fixture.componentRef.setInput('current', 'pendiente');
    await fixture.whenStable();
    expect(element<HTMLButtonElement>('button[type=submit]').disabled, 'sigue pendiente: puede decidir').toBe(false);
  });
});
