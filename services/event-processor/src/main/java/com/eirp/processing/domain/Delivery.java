package com.eirp.processing.domain;

/**
 * Posición de un intento en la vida del evento.
 *
 * @param replay reproceso autorizado por un operador; 0 es la entrega original
 * @param attempt intento dentro de ese reproceso; el primero es 1
 */
public record Delivery(int replay, int attempt) {}
