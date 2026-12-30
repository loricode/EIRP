package com.eirp.operations.change;

/**
 * Algo que una consola podría estar mostrando ya no es igual. No dice qué cambió: quien lo reciba debe consultarlo.
 *
 * @param id identificador del incidente o del fallo, o nombre del componente
 */
public record Change(Type type, String id) {

    public enum Type {
        INCIDENT,
        FAILURE,
        COMPONENT
    }
}
