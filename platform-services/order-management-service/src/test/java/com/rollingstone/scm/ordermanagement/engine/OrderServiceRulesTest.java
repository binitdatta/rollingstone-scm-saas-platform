package com.rollingstone.scm.ordermanagement.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Which customer-master blockers put an order on a CREDIT hold instead of refusing it. */
class OrderServiceRulesTest {

    @Test
    void creditProblemsHoldTheOrderEverythingElseRefusesIt() {
        assertThat(OrderService.creditOnly("CREDIT_NOT_APPROVED", "Credit of account QM-2001 is HOLD")).isTrue();
        assertThat(OrderService.creditOnly("ON_HOLD", "CREDIT hold #7 (CXL_CREDIT_HOLD) placed 2026-12-05T08:00:00Z")).isTrue();
        assertThat(OrderService.creditOnly("ON_HOLD", "FRAUD hold #8 (CHARGEBACK) placed 2026-12-05T08:00:00Z")).isFalse();
        assertThat(OrderService.creditOnly("ACCOUNT_NOT_ACTIVE", "Account SD61-0001 is DRAFT")).isFalse();
        assertThat(OrderService.creditOnly("CUSTOMER_BLOCKED", "Customer C-X is BLOCKED")).isFalse();
    }
}
