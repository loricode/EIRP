-- Las órdenes anteriores a la autenticación no tienen cliente conocido.
ALTER TABLE orders ADD client_id VARCHAR2(255 CHAR) DEFAULT 'legacy' NOT NULL;
ALTER TABLE orders MODIFY client_id DEFAULT NULL;
ALTER TABLE orders DROP CONSTRAINT uq_orders_idempotency_key;
ALTER TABLE orders ADD CONSTRAINT uq_orders_client_key UNIQUE (client_id, idempotency_key);
