package com.eirp.operations.catalog.application;

import com.eirp.operations.catalog.domain.Component;

/** Pregunta a un componente. Cada consulta debe terminar por sí misma, aunque el componente esté colgado. */
public interface ComponentProbe {

    /** Termina sin error si el componente responde. */
    void check(Component component) throws Exception;

    /** Versión en ejecución, según el propio componente. */
    String version(Component component) throws Exception;
}
