package com.rollingstone.scm.ordermanagement.returns;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The money of returns, and when the policy lets a return pass. */
class ReturnMathTest {

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void theSharesOfAnOrderAddUpToTheOrder() {
        List<ReturnMath.LineMoney> s = ReturnMath.shares(List.of(d("10"), d("10"), d("10"), d("0")), d("1"), d("2"), d("10"), 2);
        assertThat(s.stream().map(ReturnMath.LineMoney::goods).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("29");
        assertThat(s.stream().map(ReturnMath.LineMoney::tax).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("2");
        assertThat(s.stream().map(ReturnMath.LineMoney::freight).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("10");
        assertThat(s.get(3).goods()).isEqualByComparingTo("0");
    }

    @Test
    void unitByUnitNeverGivesBackMoreThanTheLineCost() {
        ReturnMath.LineMoney line = new ReturnMath.LineMoney(d("100"), d("8.25"), d("5"));
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < 7; i++) {
            sum = sum.add(ReturnMath.refund(line, d("7"), BigDecimal.valueOf(i), BigDecimal.ONE, true, d("15"), 2).total());
        }
        assertThat(sum).isEqualByComparingTo("113.25");
    }

    @Test
    void whoIsAtFaultDecidesAboutFreightAndFee() {
        ReturnMath.LineMoney line = new ReturnMath.LineMoney(d("200"), d("20"), d("10"));
        ReturnMath.Refund ours = ReturnMath.refund(line, d("10"), d("0"), d("5"), true, d("15"), 2);
        assertThat(ours.total()).isEqualByComparingTo("115");
        ReturnMath.Refund theirs = ReturnMath.refund(line, d("10"), d("0"), d("5"), false, d("15"), 2);
        assertThat(theirs.freight()).isEqualByComparingTo("0");
        assertThat(theirs.fee()).isEqualByComparingTo("15");
        assertThat(theirs.total()).isEqualByComparingTo("95");
    }

    @Test
    void currenciesWithoutCentsAndFreeGoods() {
        assertThat(ReturnMath.decimals("JPY")).isZero();
        assertThat(ReturnMath.decimals("USD")).isEqualTo(2);
        assertThat(ReturnMath.decimals("???")).isEqualTo(2);
        ReturnMath.Refund free = ReturnMath.refund(ReturnMath.shares(List.of(d("0")), d("0"), d("5"), d("5"), 2).getFirst(), d("1"), d("0"), d("1"), true, d("0"), 2);
        assertThat(free.total()).isEqualByComparingTo("0");
    }

    @Test
    void thePolicyAsksAPersonOutsideItsWindowOrLimit() {
        ReturnPolicy p = new ReturnPolicy("t", "STANDARD");
        p.setReturnDays(30);
        p.setAutoApproveLimit(d("500"));
        p.setLimitCurrency("USD");
        Instant now = Instant.parse("2027-01-31T12:00:00Z");
        assertThat(judge(p, "USD", "500", now.minus(Duration.ofDays(30)), now)).isEmpty();
        assertThat(judge(p, "USD", "500.01", now, now)).containsExactly("ABOVE_LIMIT");
        assertThat(judge(p, "USD", "1", now.minus(Duration.ofDays(31)), now)).containsExactly("OUTSIDE_WINDOW");
        assertThat(judge(p, "EUR", "1", null, now)).containsExactly("OUTSIDE_WINDOW", "OTHER_CURRENCY");
    }

    @Test
    void whatIsAgreedWithTheCustomerWinsOverTheChannel() {
        ReturnPolicy p = new ReturnPolicy("t", "B2B");
        p.setReturnDays(14);
        p.setAutoApproveLimit(d("500"));
        p.setLimitCurrency("USD");
        assertThat(ReturnService.days(p, com.rollingstone.scm.ordermanagement.remote.RemoteServices.ReturnTerms.NONE)).isEqualTo(14);
        assertThat(ReturnService.days(p, new com.rollingstone.scm.ordermanagement.remote.RemoteServices.ReturnTerms("LONG_60", 60))).isEqualTo(60);
        List<String> codes = new ArrayList<>();
        Instant now = Instant.parse("2027-01-31T12:00:00Z");
        ReturnService.judge(p, 0, "USD", d("1"), now, false, now, codes, new ArrayList<>());
        assertThat(codes).containsExactly("OUTSIDE_WINDOW");
    }

    private static List<String> judge(ReturnPolicy p, String currency, String value, Instant shipped, Instant now) {
        List<String> codes = new ArrayList<>();
        ReturnService.judge(p, p.getReturnDays(), currency, d(value), shipped, false, now, codes, new ArrayList<>());
        return codes;
    }

    @Test
    void onlyUnitsThatLeftOnTheOrderComeBack() {
        List<String> left = List.of("PB-1001", "PB-1002");
        org.assertj.core.api.Assertions.assertThat(ReturnService.match(List.of("pb-1002"), left, true, "PB")).containsExactly("PB-1002");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ReturnService.match(List.of("PB-7"), left, true, "PB")).hasMessageContaining("did not leave on this order");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ReturnService.match(List.of("PB-1001", "pb-1001"), left, true, "PB")).hasMessageContaining("twice");
        // left before serial numbers were recorded: nothing to compare with
        org.assertj.core.api.Assertions.assertThat(ReturnService.match(List.of("PB-7"), List.of(), false, "PB")).containsExactly("PB-7");
    }
}
