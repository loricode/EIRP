-- Todas las fechas se guardan en UTC.
CREATE TABLE orders (
    order_id            VARCHAR2(36)       NOT NULL,
    event_id            VARCHAR2(36)       NOT NULL,
    customer_id         VARCHAR2(64 CHAR)  NOT NULL,
    correlation_id      VARCHAR2(64)       NOT NULL,
    idempotency_key     VARCHAR2(128 CHAR) NOT NULL,
    request_fingerprint VARCHAR2(64)       NOT NULL,
    accepted_at         TIMESTAMP(6)       NOT NULL,
    CONSTRAINT pk_orders PRIMARY KEY (order_id),
    CONSTRAINT uq_orders_idempotency_key UNIQUE (idempotency_key)
);

CREATE TABLE order_line (
    order_id    VARCHAR2(36)      NOT NULL,
    line_number NUMBER(3)         NOT NULL,
    sku         VARCHAR2(64 CHAR) NOT NULL,
    quantity    NUMBER(5)         NOT NULL,
    CONSTRAINT pk_order_line PRIMARY KEY (order_id, line_number),
    CONSTRAINT uq_order_line_sku UNIQUE (order_id, sku),
    CONSTRAINT fk_order_line_order FOREIGN KEY (order_id) REFERENCES orders (order_id),
    CONSTRAINT ck_order_line_quantity CHECK (quantity BETWEEN 1 AND 10000)
);

CREATE TABLE outbox_event (
    event_id        VARCHAR2(36)        NOT NULL,
    correlation_id  VARCHAR2(64)        NOT NULL,
    routing_key     VARCHAR2(100)       NOT NULL,
    payload         CLOB                NOT NULL,
    created_at      TIMESTAMP(6)        NOT NULL,
    published_at    TIMESTAMP(6),
    failed_attempts NUMBER(10) DEFAULT 0 NOT NULL,
    last_error      VARCHAR2(500 CHAR),
    pending_since   TIMESTAMP(6) GENERATED ALWAYS AS
                        (CASE WHEN published_at IS NULL THEN created_at END) VIRTUAL,
    CONSTRAINT pk_outbox_event PRIMARY KEY (event_id),
    CONSTRAINT ck_outbox_payload CHECK (payload IS JSON)
);

-- Oracle no indexa las filas con clave nula: el índice contiene solo los eventos pendientes
-- y no crece con el historial.
CREATE INDEX ix_outbox_pending ON outbox_event (pending_since);
