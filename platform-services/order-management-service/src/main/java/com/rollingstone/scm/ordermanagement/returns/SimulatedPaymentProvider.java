package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** No money moves: every refund is answered PAID with a reference that starts with SIM-, the same one for the same refund. */
@Component
public class SimulatedPaymentProvider implements PaymentProvider {

    @Override
    public Answer refund(UUID refundId, String orderNumber, BigDecimal amount, String currency) {
        return new Answer("SIM-" + refundId.toString().substring(0, 13).toUpperCase(java.util.Locale.ROOT), "PAID");
    }
}
