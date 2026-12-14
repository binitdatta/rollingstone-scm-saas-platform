package com.rollingstone.scm.supplier.catalog.handlers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.SupplierIntegrationProfile.Channel;
import com.rollingstone.scm.supplier.model.SupplierRiskAssessment.RiskLevel;

class SupplierRulesTest {

    private static String code(Throwable t) {
        return ((ApiException) t).errorCode();
    }

    @Test
    void maskedAccountShowsOnlyTheLastFour() {
        assertThatCode(() -> Rules.maskedAccount("****6789")).doesNotThrowAnyException();
        assertThatCode(() -> Rules.maskedAccount("DE89****3000")).doesNotThrowAnyException();
        for (String bad : new String[] {"123456789", "DE89370400440532013000", "**6789", "****67", "12****6789"}) {
            assertThatThrownBy(() -> Rules.maskedAccount(bad)).satisfies(t -> assertThat(code(t)).isEqualTo("ACCOUNT_NOT_MASKED"));
        }
    }

    @Test
    void secretsAreVaultReferencesNeverValues() {
        assertThat(Rules.secretRef("vault://scm/acme/suppliers/canco/tax-id", "taxIdentifierRef")).isEqualTo("vault://scm/acme/suppliers/canco/tax-id");
        assertThat(Rules.secretRef("  ", "taxIdentifierRef")).isNull();
        assertThatThrownBy(() -> Rules.secretRef("12-3456789", "taxIdentifierRef"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("SECRET_NOT_REFERENCE"));
        assertThatThrownBy(() -> Rules.secretRef("https://user:pw@host/x", "credentialSecretRef"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("SECRET_NOT_REFERENCE"));
    }

    @Test
    void partnerIdentifierFollowsTheChannel() {
        assertThatCode(() -> Rules.partnerIdentifier(Channel.EDI, "01:802114577")).doesNotThrowAnyException();
        assertThatCode(() -> Rules.partnerIdentifier(Channel.EDI, "ZZ:ACMESUPP01")).doesNotThrowAnyException();
        assertThatThrownBy(() -> Rules.partnerIdentifier(Channel.EDI, "ACMESUPP01"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PARTNER_IDENTIFIER"));
        assertThatThrownBy(() -> Rules.partnerIdentifier(Channel.EDI, "02:ACME"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PARTNER_IDENTIFIER"));
        assertThatCode(() -> Rules.partnerIdentifier(Channel.API, "voltix-prod")).doesNotThrowAnyException();
    }

    @Test
    void riskLevelBandsFollowTheScore() {
        assertThat(Rules.levelFor(new BigDecimal("0"))).isEqualTo(RiskLevel.LOW);
        assertThat(Rules.levelFor(new BigDecimal("24.99"))).isEqualTo(RiskLevel.LOW);
        assertThat(Rules.levelFor(new BigDecimal("25"))).isEqualTo(RiskLevel.MEDIUM);
        assertThat(Rules.levelFor(new BigDecimal("62"))).isEqualTo(RiskLevel.HIGH);
        assertThat(Rules.levelFor(new BigDecimal("75"))).isEqualTo(RiskLevel.CRITICAL);
    }

    @Test
    void periodsAreHalfOpen() {
        LocalDate jan = LocalDate.parse("2027-01-01");
        LocalDate feb = LocalDate.parse("2027-02-01");
        LocalDate mar = LocalDate.parse("2027-03-01");
        assertThat(Rules.overlaps(jan, feb, feb, mar)).isFalse();            // back to back: no overlap
        assertThat(Rules.overlaps(jan, mar, feb, null)).isTrue();            // open-ended overlaps
        assertThat(Rules.covers(jan, feb, jan)).isTrue();
        assertThat(Rules.covers(jan, feb, feb)).isFalse();
        Instant a = Instant.parse("2027-01-01T00:00:00Z");
        Instant b = Instant.parse("2027-06-01T00:00:00Z");
        assertThat(Rules.overlaps(a, b, b, null)).isFalse();
        assertThatThrownBy(() -> Rules.period(feb, jan, "periodStart", "periodEnd")).satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PERIOD"));
        assertThatThrownBy(() -> Rules.period(b, a)).satisfies(t -> assertThat(code(t)).isEqualTo("INVALID_PERIOD"));
    }

    @Test
    void minimumOrderIsAWholeNumberOfMultiples() {
        assertThat(Rules.wholeMultiple(new BigDecimal("100"), new BigDecimal("10"))).isTrue();
        assertThat(Rules.wholeMultiple(new BigDecimal("105"), new BigDecimal("10"))).isFalse();
        assertThat(Rules.wholeMultiple(new BigDecimal("2.5"), new BigDecimal("0.5"))).isTrue();
    }

    @Test
    void codeListsAreCheckedAndNormalised() {
        assertThat(Rules.oneOf("registered", Rules.ADDRESS_TYPES, "addressType")).isEqualTo("REGISTERED");
        assertThatThrownBy(() -> Rules.oneOf("HOME", Rules.ADDRESS_TYPES, "addressType"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("UNKNOWN_ADDRESS_TYPE"));
    }

    @Test
    void numbersAreShownPlain() {
        assertThat(Rules.plain(new BigDecimal("24.000000"))).isEqualTo("24");
        assertThat(Rules.num(new BigDecimal("1200.000000")).toPlainString()).isEqualTo("1200");
    }
}
