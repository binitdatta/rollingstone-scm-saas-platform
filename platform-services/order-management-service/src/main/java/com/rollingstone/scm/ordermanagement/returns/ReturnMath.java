package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;

/**
 * The money of a return. An order's discount, tax and freight are shared out over its lines by value, and a line's
 * money over its units, always as the difference of two running totals. So the parts add up to exactly the whole:
 * however many returns an order has, they can never give back more than the customer paid.
 */
public final class ReturnMath {

    /** What one order line cost the customer: goods after discount, tax, freight. */
    public record LineMoney(BigDecimal goods, BigDecimal tax, BigDecimal freight) {
    }

    /** The refund of some units of a line; {@code total} = goods + tax + freight - fee. */
    public record Refund(BigDecimal goods, BigDecimal tax, BigDecimal freight, BigDecimal fee) {
        public BigDecimal total() {
            return goods.add(tax).add(freight).subtract(fee);
        }
    }

    private ReturnMath() {
    }

    /** Decimals of the currency: 2 for USD, 0 for JPY. */
    public static int decimals(String currency) {
        try {
            return Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        } catch (IllegalArgumentException e) {
            return 2;
        }
    }

    /** Shares an order's totals over its lines. {@code values}: quantity x price of each line, in line order. */
    public static List<LineMoney> shares(List<BigDecimal> values, BigDecimal discount, BigDecimal tax, BigDecimal freight, int decimals) {
        BigDecimal subtotal = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<LineMoney> out = new ArrayList<>();
        BigDecimal before = BigDecimal.ZERO;
        for (BigDecimal v : values) {
            BigDecimal after = before.add(v);
            BigDecimal goods = between(subtotal.subtract(zero(discount)).max(BigDecimal.ZERO), before, after, subtotal, decimals);
            out.add(new LineMoney(goods, between(zero(tax), before, after, subtotal, decimals), between(zero(freight), before, after, subtotal, decimals)));
            before = after;
        }
        return out;
    }

    /**
     * The refund of {@code qty} units of a line of {@code ordered} units, of which {@code already} are refunded. When
     * the seller is at fault the freight goes back too and there is no fee.
     */
    public static Refund refund(LineMoney line, BigDecimal ordered, BigDecimal already, BigDecimal qty, boolean sellerFault, BigDecimal feePct, int decimals) {
        BigDecimal to = already.add(qty);
        BigDecimal goods = between(line.goods(), already, to, ordered, decimals);
        BigDecimal tax = between(line.tax(), already, to, ordered, decimals);
        BigDecimal freight = sellerFault ? between(line.freight(), already, to, ordered, decimals) : BigDecimal.ZERO;
        BigDecimal fee = sellerFault ? BigDecimal.ZERO : goods.multiply(zero(feePct)).divide(BigDecimal.valueOf(100), decimals, RoundingMode.HALF_UP);
        return new Refund(goods, tax, freight, fee);
    }

    private static BigDecimal between(BigDecimal total, BigDecimal from, BigDecimal to, BigDecimal whole, int decimals) {
        if (whole.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return running(total, to, whole, decimals).subtract(running(total, from, whole, decimals));
    }

    private static BigDecimal running(BigDecimal total, BigDecimal part, BigDecimal whole, int decimals) {
        return total.multiply(part.min(whole)).divide(whole, decimals, RoundingMode.HALF_UP);
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
