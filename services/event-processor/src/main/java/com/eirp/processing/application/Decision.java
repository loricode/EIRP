package com.eirp.processing.application;

/** Qué hacer con el mensaje una vez tratado el evento. */
public sealed interface Decision {

    /** El evento terminó y su estado quedó guardado. */
    record Complete() implements Decision {}

    /** Falló por una causa transitoria: esperar y volver a intentarlo. */
    record Retry(int failedAttempt) implements Decision {}

    /** No se pudo guardar el estado: repetir más tarde sin gastar un intento. */
    record Postpone(int attempt) implements Decision {}

    record DeadLetter(int attempts, String reason) implements Decision {}
}
