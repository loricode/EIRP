/** Lo que devuelven las API. Solo los campos que la consola usa. */
export interface Page<T> {
  items: T[];
  next: number | null;
}

export type IncidentState = 'OPEN' | 'ACKNOWLEDGED' | 'RECOVERED' | 'CLOSED';
export type Severity = 'WARNING' | 'CRITICAL';
export type HealthStatus = 'UP' | 'DOWN' | 'UNKNOWN';
export type Criticality = 'HARD' | 'SOFT';
export type Effect = 'UNAVAILABLE' | 'DEGRADED';

export interface Incident {
  id: string;
  component: string;
  state: IncidentState;
  severity: Severity;
  startedAt: string;
  detectedAt: string;
  assignee: { id: string; name: string } | null;
  recoveredAt: string | null;
  closedAt: string | null;
  cause: string | null;
  relapses: number;
}

export interface Impact {
  component: string;
  effect: Effect;
}

export interface IncidentDetail {
  incident: Incident;
  durationSeconds: number;
  context: {
    inCatalog: boolean;
    owner: string | null;
    runbook: string | null;
    version: string | null;
    dependencies: { component: string; criticality: Criticality; health: HealthStatus }[];
    impact: Impact[];
    openFailures: number | null;
  } | null;
  possibleOrigins: { incidentId: string; component: string; state: IncidentState; startedAt: string }[];
  alerts: { fingerprint: string; name: string; severity: Severity; summary: string | null; startedAt: string; endedAt: string | null }[];
  history: { occurredAt: string; type: string; actorName: string | null; detail: string | null }[];
  links: { dashboard: string; openFailures: string | null };
}

export type FailureState = 'OPEN' | 'REPLAY_REQUESTED' | 'REPLAYING' | 'RESOLVED' | 'DISCARDED';

export interface Failure {
  id: string;
  eventId: string | null;
  correlationId: string | null;
  state: FailureState;
  replay: number;
  attempts: number;
  reason: string;
  outcome: string | null;
  failedAt: string;
  updatedAt: string;
}

export interface FailureDetail {
  failure: Failure;
  traceId: string | null;
  payload: string | null;
  replays: {
    number: number;
    requestedBy: string;
    reason: string;
    requestedAt: string;
    publishedAt: string | null;
    finishedAt: string | null;
    outcome: string | null;
  }[];
}

export interface ReplayResult {
  failureId: string;
  accepted: boolean;
  state: FailureState | null;
}

export interface CatalogEntry {
  component: {
    name: string;
    kind: 'SERVICE' | 'INFRASTRUCTURE';
    description: string;
    owner: string;
    runbook: string;
    dependencies: { component: string; criticality: Criticality }[];
  };
  health: { status: HealthStatus; since: string | null };
  version: string | null;
}

export interface AuditEntry {
  id: number;
  occurredAt: string;
  operatorName: string;
  action: string;
  failureId: string | null;
  incidentId: string | null;
  reason: string | null;
}

/** El componente cuyos eventos acaban en fallos pendientes de decisión. */
export const CONSUMER = 'event-processor';
