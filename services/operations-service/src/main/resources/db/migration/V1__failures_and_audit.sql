-- Las tablas pertenecen al usuario que ejecuta las migraciones. El servicio funciona con ${app_user},
-- que recibe al final solo los permisos que necesita. Todas las fechas se guardan en UTC.
CREATE TABLE failed_event (
    failure_id     VARCHAR2(36)       NOT NULL,
    sequence_no    NUMBER(19)         GENERATED ALWAYS AS IDENTITY,
    event_key      VARCHAR2(64)       NOT NULL,
    event_id       VARCHAR2(36),
    message_id     VARCHAR2(255 CHAR),
    correlation_id VARCHAR2(255 CHAR),
    content_type   VARCHAR2(255 CHAR),
    payload        BLOB               NOT NULL,
    state          VARCHAR2(20)       NOT NULL,
    replay_number  NUMBER(10)         NOT NULL,
    attempts       NUMBER(10)         NOT NULL,
    reason         VARCHAR2(1000 CHAR) NOT NULL,
    outcome        VARCHAR2(20),
    failed_at      TIMESTAMP(6)       NOT NULL,
    updated_at     TIMESTAMP(6)       NOT NULL,
    checked_at     TIMESTAMP(6),
    CONSTRAINT pk_failed_event PRIMARY KEY (failure_id),
    CONSTRAINT uq_failed_event_key UNIQUE (event_key),
    CONSTRAINT uq_failed_event_sequence UNIQUE (sequence_no),
    CONSTRAINT ck_failed_event_state
        CHECK (state IN ('OPEN', 'REPLAY_REQUESTED', 'REPLAYING', 'RESOLVED', 'DISCARDED'))
);

CREATE INDEX ix_failed_event_state ON failed_event (state, sequence_no);

CREATE TABLE replay (
    failure_id    VARCHAR2(36)       NOT NULL,
    replay_number NUMBER(10)         NOT NULL,
    requested_by  VARCHAR2(255 CHAR) NOT NULL,
    reason        VARCHAR2(500 CHAR) NOT NULL,
    requested_at  TIMESTAMP(6)       NOT NULL,
    published_at  TIMESTAMP(6),
    finished_at   TIMESTAMP(6),
    outcome       VARCHAR2(20),
    CONSTRAINT pk_replay PRIMARY KEY (failure_id, replay_number),
    CONSTRAINT fk_replay_failure FOREIGN KEY (failure_id) REFERENCES failed_event (failure_id)
);

-- Sin clave foránea: el registro debe sobrevivir a cualquier limpieza de los fallos.
CREATE TABLE audit_entry (
    entry_id      NUMBER(19)         GENERATED ALWAYS AS IDENTITY,
    occurred_at   TIMESTAMP(6)       NOT NULL,
    operator_id   VARCHAR2(255 CHAR) NOT NULL,
    operator_name VARCHAR2(255 CHAR) NOT NULL,
    action        VARCHAR2(30)       NOT NULL,
    failure_id    VARCHAR2(36)       NOT NULL,
    event_id      VARCHAR2(36),
    reason        VARCHAR2(500 CHAR) NOT NULL,
    CONSTRAINT pk_audit_entry PRIMARY KEY (entry_id)
);

CREATE INDEX ix_audit_entry_failure ON audit_entry (failure_id, entry_id);

GRANT SELECT, INSERT, UPDATE ON failed_event TO ${app_user};
GRANT SELECT, INSERT, UPDATE ON replay TO ${app_user};
GRANT SELECT, INSERT ON audit_entry TO ${app_user};
