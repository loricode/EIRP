package com.eirp.processing.application;

import com.eirp.processing.domain.OrderAccepted;
import com.eirp.processing.domain.Outcome;

public interface ReservationLedger {

    /** Aplica el evento o, si ya se aplicó, devuelve el resultado que tuvo entonces. */
    Outcome reserveOnce(OrderAccepted event);
}
