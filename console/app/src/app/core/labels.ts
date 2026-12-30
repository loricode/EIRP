import type { ApiError } from './api';

/** Texto y símbolo de cada valor de las API. El símbolo evita que el significado dependa del color. */
export interface Label {
  text: string;
  icon: string;
  tone: 'bad' | 'warn' | 'good' | 'quiet';
}

const LABELS: Record<string, Label> = {
  OPEN: { text: 'Abierto', icon: '●', tone: 'bad' },
  ACKNOWLEDGED: { text: 'Atendido', icon: '◐', tone: 'warn' },
  RECOVERED: { text: 'Recuperado', icon: '↺', tone: 'good' },
  CLOSED: { text: 'Cerrado', icon: '✓', tone: 'quiet' },
  CRITICAL: { text: 'Crítico', icon: '▲', tone: 'bad' },
  WARNING: { text: 'Aviso', icon: '△', tone: 'warn' },
  UP: { text: 'Responde', icon: '✓', tone: 'good' },
  DOWN: { text: 'No responde', icon: '✕', tone: 'bad' },
  UNKNOWN: { text: 'Sin comprobar', icon: '?', tone: 'quiet' },
  PENDING: { text: 'Pendiente', icon: '●', tone: 'bad' },
  REPLAY_REQUESTED: { text: 'Reproceso pedido', icon: '→', tone: 'warn' },
  REPLAYING: { text: 'Reprocesando', icon: '⟳', tone: 'warn' },
  RESOLVED: { text: 'Resuelto', icon: '✓', tone: 'good' },
  DISCARDED: { text: 'Descartado', icon: '⊘', tone: 'quiet' },
  UNAVAILABLE: { text: 'Deja de funcionar', icon: '✕', tone: 'bad' },
  DEGRADED: { text: 'Funciona con límites', icon: '△', tone: 'warn' },
};

export function label(value: string): Label {
  return LABELS[value] ?? { text: value, icon: '·', tone: 'quiet' };
}

/** «Abierto» es un incidente; un fallo en el mismo estado espera una decisión. */
export function failureLabel(state: string): string {
  return state === 'OPEN' ? 'PENDING' : state;
}

export const HISTORY: Record<string, string> = {
  OPENED: 'Se abrió el incidente',
  ALERT_STARTED: 'Empezó una alerta',
  ALERT_ENDED: 'Terminó una alerta',
  ACKNOWLEDGED: 'Se hizo cargo',
  RECOVERED: 'Terminaron todas las alertas',
  RELAPSED: 'El problema volvió',
  CLOSED: 'Se cerró',
};

export const ACTIONS: Record<string, string> = {
  REPLAY_REQUESTED: 'Reprocesó un fallo',
  FAILURE_DISCARDED: 'Descartó un fallo',
  INCIDENT_ACKNOWLEDGED: 'Se hizo cargo de un incidente',
  INCIDENT_CLOSED: 'Cerró un incidente',
};

export const OUTCOMES: Record<string, string> = {
  PROCESSED: 'Procesado: se reservó el inventario',
  REJECTED: 'Rechazado: no había inventario suficiente',
  FAILED: 'Volvió a fallar',
};

/** Qué le pasó a una petición, en palabras de quien usa la consola. */
export function explain(error: ApiError): string {
  if (error.status === 401) {
    return 'Tu sesión terminó. Copia lo que estés escribiendo antes de volver a entrar.';
  }
  if (error.status === 403) {
    return 'No tienes permiso para esta operación.';
  }
  if (error.status === 404) {
    return 'No existe, o la dirección no es correcta.';
  }
  if (error.status === 429) {
    return 'Demasiadas peticiones seguidas.';
  }
  if (error.status === 0) {
    return 'No hay conexión con la consola.';
  }
  if (error.reason === 'identity_unavailable') {
    return 'El servidor de identidad no responde y tu acceso debe renovarse. Tu sesión se conserva.';
  }
  return error.status >= 500 ? 'El servicio no responde.' : 'El servidor rechazó la petición.';
}
