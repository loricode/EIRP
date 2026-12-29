-- Contextos W3C: el del último fallo del evento y el de la petición del operador. Nulos en los datos anteriores.
ALTER TABLE failed_event ADD trace_context VARCHAR2(55);
ALTER TABLE replay ADD trace_context VARCHAR2(55);
