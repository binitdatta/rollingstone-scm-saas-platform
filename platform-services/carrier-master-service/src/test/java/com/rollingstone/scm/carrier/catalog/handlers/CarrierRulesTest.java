package com.rollingstone.scm.carrier.catalog.handlers;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.functions.Promise;
import com.rollingstone.scm.carrier.model.Carrier.CarrierType;
import com.rollingstone.scm.carrier.model.CarrierIntegrationProfile.Channel;
import com.rollingstone.scm.carrier.model.CarrierService.Mode;

class CarrierRulesTest {

    private static String code(Runnable r) {
        try {
            r.run();
            return null;
        } catch (ApiException e) {
            return e.errorCode();
        }
    }

    private static BigDecimal d(String s) {
        return s == null ? null : new BigDecimal(s);
    }

    @Test
    void carrierTypeDecidesTheModesItSells() {
        assertThat(Rules.modeOffered(CarrierType.LTL, Mode.FTL)).isTrue();
        assertThat(Rules.modeOffered(CarrierType.PARCEL, Mode.COURIER)).isTrue();
        assertThat(Rules.modeOffered(CarrierType.PARCEL, Mode.FTL)).isFalse();
        assertThat(Rules.modeOffered(CarrierType.OCEAN, Mode.AIR)).isFalse();
        for (Mode m : Mode.values()) {
            assertThat(Rules.modeOffered(CarrierType.MULTIMODAL, m)).isTrue();
        }
    }

    @Test
    void periodsOverlapInclusivelyAndOpenEndsRunForever() {
        LocalDate jan1 = LocalDate.of(2026, 1, 1), jun30 = LocalDate.of(2026, 6, 30), jul1 = LocalDate.of(2026, 7, 1);
        assertThat(Rules.overlaps(jan1, jun30, jun30, null)).isTrue();          // the same last/first day
        assertThat(Rules.overlaps(jan1, jun30, jul1, null)).isFalse();
        assertThat(Rules.overlaps(jan1, null, LocalDate.of(2030, 1, 1), null)).isTrue();
        assertThat(Rules.covers(jan1, jun30, jun30)).isTrue();
        assertThat(Rules.covers(jan1, jun30, jul1)).isFalse();
        assertThat(code(() -> Rules.period(jun30, jan1))).isEqualTo("INVALID_PERIOD");
        assertThat(code(() -> Rules.period(jan1, jan1))).isNull();
    }

    @Test
    void ratesMustLieInsideTheirContract() {
        LocalDate from = LocalDate.of(2026, 1, 1), to = LocalDate.of(2027, 12, 31);
        assertThat(Rules.within(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 12, 31), from, to)).isTrue();
        assertThat(Rules.within(from, to, from, to)).isTrue();
        assertThat(Rules.within(LocalDate.of(2025, 12, 31), to, from, to)).isFalse();
        assertThat(Rules.within(from, null, from, to)).isFalse();               // open rate in a closed contract
        assertThat(Rules.within(from, null, from, null)).isTrue();
    }

    @Test
    void bandsAreHalfOpenSoNeighboursTouchWithoutOverlapping() {
        assertThat(Rules.bandsOverlap(d("0"), d("500"), d("500"), d("2000"))).isFalse();
        assertThat(Rules.bandsOverlap(d("0"), d("500"), d("499.99"), d("2000"))).isTrue();
        assertThat(Rules.bandsOverlap(d("2000"), null, d("9000"), d("12000"))).isTrue();   // open upper end
        assertThat(Rules.inBand(d("500"), d("2000"), d("500"))).isTrue();
        assertThat(Rules.inBand(d("0"), d("500"), d("500"))).isFalse();
        assertThat(Rules.inBand(d("9000"), null, d("50000"))).isTrue();
        assertThat(code(() -> Rules.band(d("500"), d("500"), "lowerBound", "upperBound"))).isEqualTo("INVALID_BAND");
        assertThat(code(() -> Rules.band(d("500"), null, "lowerBound", "upperBound"))).isNull();
    }

    @Test
    void postalCodesCompareWithoutSpacesAndInUpperCase() {
        assertThat(Rules.postal("ls1 4ap")).isEqualTo("LS14AP");
        assertThat(Rules.postal("60601-1234")).isEqualTo("606011234");
    }

    @Test
    void sitesNeedARegionTimeZone() {
        assertThat(code(() -> Rules.timeZone("America/Chicago"))).isNull();
        assertThat(code(() -> Rules.timeZone("UTC"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("Etc/GMT+5"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("Mars/Olympus"))).isEqualTo("INVALID_TIME_ZONE");
    }

    @Test
    void documentsAreObjectKeysAndCredentialsAreVaultReferences() {
        assertThat(Rules.objectKey(" carriers/glf/coi-cargo-2026.pdf ", "documentRef")).isEqualTo("carriers/glf/coi-cargo-2026.pdf");
        assertThat(code(() -> Rules.objectKey("/carriers/x.pdf", "documentRef"))).isEqualTo("INVALID_OBJECT_KEY");
        assertThat(code(() -> Rules.objectKey("https://files.example/x.pdf", "documentRef"))).isEqualTo("INVALID_OBJECT_KEY");
        assertThat(code(() -> Rules.objectKey("carriers/../secrets.txt", "documentRef"))).isEqualTo("INVALID_OBJECT_KEY");

        assertThat(Rules.secretRef(" ", "secretRef")).isNull();
        assertThat(Rules.secretRef("vault://carriers/glf/api-key", "secretRef")).isEqualTo("vault://carriers/glf/api-key");
        assertThat(code(() -> Rules.secretRef("s3cr3t-Passw0rd", "secretRef"))).isEqualTo("SECRET_NOT_REFERENCE");
        assertThat(Rules.credentialsInUrl("sftp://glf:hunter2@sftp.example.com/in")).isTrue();
        assertThat(Rules.credentialsInUrl("https://api.example.com/v1/tenders")).isFalse();
    }

    @Test
    void partnerIdentifiersFollowTheChannel() {
        assertThat(code(() -> Rules.partnerIdentifier(Channel.EDI, "02:GLFT"))).isNull();
        assertThat(code(() -> Rules.partnerIdentifier(Channel.EDI, "GLFT"))).isEqualTo("INVALID_PARTNER_IDENTIFIER");
        assertThat(code(() -> Rules.partnerIdentifier(Channel.EDI, "03:GLFT"))).isEqualTo("INVALID_PARTNER_IDENTIFIER");
        assertThat(code(() -> Rules.partnerIdentifier(Channel.SFTP, "acme_glf"))).isNull();
        assertThat(code(() -> Rules.partnerIdentifier(Channel.SFTP, "ACME"))).isEqualTo("INVALID_PARTNER_IDENTIFIER");
        assertThat(code(() -> Rules.partnerIdentifier(Channel.API, "acme-client-01"))).isNull();
    }

    @Test
    void unknownOptionsNameTheField() {
        assertThat(code(() -> Rules.oneOf("PIRATE", Rules.CONTACT_ROLES, "contactRole"))).isEqualTo("UNKNOWN_CONTACT_ROLE");
        assertThat(Rules.oneOf(" dispatch ", Rules.CONTACT_ROLES, "contactRole")).isEqualTo("DISPATCH");
        assertThat(code(() -> Rules.oneOf("HOVERCRAFT", Mode.class, "mode"))).isEqualTo("UNKNOWN_MODE");
    }

    @Test
    void transitCountsWorkingDays() {
        // Friday 2026-12-18 + 1 working day = Monday 2026-12-21
        assertThat(Promise.addWorkingDays(LocalDate.of(2026, 12, 18), 1)).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(Promise.addWorkingDays(LocalDate.of(2026, 12, 15), 2)).isEqualTo(LocalDate.of(2026, 12, 17));
    }

    @Test
    void numbersShowWithoutTrailingZerosOrExponents() {
        assertThat(Rules.plain(d("1450.000000"))).isEqualTo("1450");
        assertThat(Rules.plain(d("0.420000"))).isEqualTo("0.42");
        assertThat(Rules.num(d("750000.000000")).toString()).isEqualTo("750000");
    }
}
