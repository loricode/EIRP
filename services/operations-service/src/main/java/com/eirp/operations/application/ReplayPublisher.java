package com.eirp.operations.application;

import com.eirp.operations.application.FailureStore.PendingReplay;
import java.util.List;

public interface ReplayPublisher {

    /** Devuelve, en el mismo orden, el error de cada reproceso o nulo si la mensajería lo confirmó. */
    List<String> publish(List<PendingReplay> replays);
}
