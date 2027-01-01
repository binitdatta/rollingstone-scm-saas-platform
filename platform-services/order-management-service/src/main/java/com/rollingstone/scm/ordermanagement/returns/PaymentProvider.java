package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Where refunds are paid out. The platform has no payment provider yet: {@link SimulatedPaymentProvider} stands in for
 * one. A real one replaces that class; {@code refundId} is its idempotency key, so asking twice pays once. It must then
 * be called outside the database transaction, from a command log like the one of inventory.
 */
public interface PaymentProvider {

    /** The provider's answer: its own reference and PAID. */
    record Answer(String reference, String result) {
    }

    Answer refund(UUID refundId, String orderNumber, BigDecimal amount, String currency);
}
