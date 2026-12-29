-- Todas las fechas se guardan en UTC.
CREATE TABLE inventory (
    sku       VARCHAR2(64 CHAR) NOT NULL,
    available NUMBER(10)        NOT NULL,
    CONSTRAINT pk_inventory PRIMARY KEY (sku),
    CONSTRAINT ck_inventory_available CHECK (available >= 0)
);

-- La clave primaria garantiza que cada evento se aplica una sola vez.
CREATE TABLE processed_event (
    event_id         VARCHAR2(36) NOT NULL,
    order_id         VARCHAR2(36) NOT NULL,
    rejection_reason VARCHAR2(1000 CHAR),
    processed_at     TIMESTAMP(6) NOT NULL,
    CONSTRAINT pk_processed_event PRIMARY KEY (event_id)
);

CREATE TABLE reservation (
    event_id VARCHAR2(36)      NOT NULL,
    sku      VARCHAR2(64 CHAR) NOT NULL,
    quantity NUMBER(10)        NOT NULL,
    CONSTRAINT pk_reservation PRIMARY KEY (event_id, sku),
    CONSTRAINT fk_reservation_event FOREIGN KEY (event_id) REFERENCES processed_event (event_id),
    CONSTRAINT fk_reservation_sku FOREIGN KEY (sku) REFERENCES inventory (sku)
);

-- Oracle no crea índices para las claves foráneas.
CREATE INDEX ix_reservation_sku ON reservation (sku);
