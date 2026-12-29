-- Contexto W3C de la petición que creó el evento. Nulo en los eventos anteriores.
ALTER TABLE outbox_event ADD trace_context VARCHAR2(55);
