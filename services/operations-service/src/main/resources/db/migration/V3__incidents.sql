CREATE TABLE incident (
    incident_id     VARCHAR2(36)       NOT NULL,
    sequence_no     NUMBER(19)         GENERATED ALWAYS AS IDENTITY,
    component       VARCHAR2(100 CHAR) NOT NULL,
    state           VARCHAR2(20)       NOT NULL,
    severity        VARCHAR2(20)       NOT NULL,
    started_at      TIMESTAMP(6)       NOT NULL,
    detected_at     TIMESTAMP(6)       NOT NULL,
    assignee_id     VARCHAR2(255 CHAR),
    assignee_name   VARCHAR2(255 CHAR),
    acknowledged_at TIMESTAMP(6),
    recovered_at    TIMESTAMP(6),
    closed_at       TIMESTAMP(6),
    cause           VARCHAR2(500 CHAR),
    relapses        NUMBER(10)         NOT NULL,
    context         CLOB,
    updated_at      TIMESTAMP(6)       NOT NULL,
    CONSTRAINT pk_incident PRIMARY KEY (incident_id),
    CONSTRAINT uq_incident_sequence UNIQUE (sequence_no),
    CONSTRAINT ck_incident_state CHECK (state IN ('OPEN', 'ACKNOWLEDGED', 'RECOVERED', 'CLOSED')),
    CONSTRAINT ck_incident_severity CHECK (severity IN ('WARNING', 'CRITICAL')),
    CONSTRAINT ck_incident_context CHECK (context IS JSON)
);

-- Un solo incidente sin cerrar por componente, aunque lleguen dos alertas a la vez. Oracle no guarda en el índice
-- las filas cuyo valor es nulo, así que los cerrados no cuentan.
CREATE UNIQUE INDEX uq_incident_unclosed ON incident (CASE WHEN state <> 'CLOSED' THEN component END);
CREATE INDEX ix_incident_component ON incident (component, sequence_no);
CREATE INDEX ix_incident_state ON incident (state, sequence_no);

CREATE TABLE incident_alert (
    incident_id  VARCHAR2(36)       NOT NULL,
    fingerprint  VARCHAR2(100 CHAR) NOT NULL,
    name         VARCHAR2(200 CHAR) NOT NULL,
    severity     VARCHAR2(20)       NOT NULL,
    summary      VARCHAR2(500 CHAR),
    started_at   TIMESTAMP(6)       NOT NULL,
    last_seen_at TIMESTAMP(6)       NOT NULL,
    ended_at     TIMESTAMP(6),
    CONSTRAINT pk_incident_alert PRIMARY KEY (incident_id, fingerprint),
    CONSTRAINT fk_incident_alert FOREIGN KEY (incident_id) REFERENCES incident (incident_id)
);

CREATE TABLE incident_history (
    entry_id    NUMBER(19)         GENERATED ALWAYS AS IDENTITY,
    incident_id VARCHAR2(36)       NOT NULL,
    occurred_at TIMESTAMP(6)       NOT NULL,
    type        VARCHAR2(20)       NOT NULL,
    -- Nulo si lo hizo el propio sistema.
    actor_name  VARCHAR2(255 CHAR),
    detail      VARCHAR2(1000 CHAR),
    CONSTRAINT pk_incident_history PRIMARY KEY (entry_id),
    CONSTRAINT fk_incident_history FOREIGN KEY (incident_id) REFERENCES incident (incident_id)
);

CREATE INDEX ix_incident_history ON incident_history (incident_id, entry_id);

-- Cada registro de auditoría es sobre un fallo o sobre un incidente. Hacerse cargo no exige un motivo.
ALTER TABLE audit_entry ADD incident_id VARCHAR2(36);
ALTER TABLE audit_entry MODIFY (failure_id NULL, reason NULL);
ALTER TABLE audit_entry ADD CONSTRAINT ck_audit_entry_subject
    CHECK (NVL2(failure_id, 1, 0) + NVL2(incident_id, 1, 0) = 1);
CREATE INDEX ix_audit_entry_incident ON audit_entry (incident_id, entry_id);

GRANT SELECT, INSERT, UPDATE ON incident TO ${app_user};
GRANT SELECT, INSERT, UPDATE ON incident_alert TO ${app_user};
GRANT SELECT, INSERT ON incident_history TO ${app_user};
