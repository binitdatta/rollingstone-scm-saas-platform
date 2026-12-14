package com.rollingstone.scm.reference.functions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Locale;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.Currency;
import com.rollingstone.scm.reference.model.PaymentTerm;
import com.rollingstone.scm.reference.tenant.TenantContext;

/**
 * Due date and early-payment discount of an invoice under a payment term. With a calendar, a due or discount date
 * that falls on a non-working day moves to the next working day (a common contract clause).
 */
@Service
public class PaymentTermService {

    public record Schedule(String paymentTerm, LocalDate invoiceDate, LocalDate dueDate, boolean dueDateRolled,
                           LocalDate discountDate, boolean discountDateRolled, String discountPercent, BigDecimal amount,
                           String currency, BigDecimal discountAmount, BigDecimal amountIfPaidByDiscountDate, String calendar) {
    }

    private final TenantContext tenants;
    private final PaymentTerm.Repository terms;
    private final Currency.Repository currencies;
    private final CalendarService calendars;

    public PaymentTermService(TenantContext tenants, PaymentTerm.Repository terms, Currency.Repository currencies, CalendarService calendars) {
        this.tenants = tenants;
        this.terms = terms;
        this.currencies = currencies;
        this.calendars = calendars;
    }

    @Transactional(readOnly = true)
    public Schedule schedule(String tenant, String code, LocalDate invoiceDate, BigDecimal amount, String currencyCode, String calendarCode) {
        TenantContext.Scope scope = tenants.read(tenant);
        if (invoiceDate == null) {
            throw new ApiException.BadRequest("INVOICE_DATE_REQUIRED", "invoiceDate is required");
        }
        PaymentTerm term = terms.findByTenantIdAndCode(scope.tenantId(), code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("PaymentTerm", code));
        if (!term.isActive()) {
            throw new ApiException.BusinessRule("REFERENCE_NOT_ACTIVE", "Payment term " + term.getCode() + " is " + term.getLifecycleStatus());
        }
        LocalDate due = invoiceDate.plusDays(term.getNetDays());
        LocalDate dueRolled = calendarCode == null ? due : calendars.onOrAfter(scope.tenantId(), calendarCode, due);
        LocalDate discount = term.getDiscountDays() == null ? null : invoiceDate.plusDays(term.getDiscountDays());
        LocalDate discountRolled = discount == null || calendarCode == null ? discount : calendars.onOrAfter(scope.tenantId(), calendarCode, discount);

        Integer scale = null;
        String currency = null;
        if (currencyCode != null && !currencyCode.isBlank()) {
            Currency c = currencies.findByTenantIdAndCode(scope.tenantId(), currencyCode.trim().toUpperCase(Locale.ROOT))
                    .filter(Currency::isActive)
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_REFERENCE", "currency: no ACTIVE currency '" + currencyCode + "'"));
            scale = c.getMinorUnits();
            currency = c.getCode();
        }
        BigDecimal discountAmount = null;
        BigDecimal payable = null;
        if (amount != null) {
            int s = scale != null ? scale : Math.max(amount.scale(), 2);
            BigDecimal pct = term.getDiscountPercent() == null ? BigDecimal.ZERO : term.getDiscountPercent();
            discountAmount = amount.multiply(pct).divide(BigDecimal.valueOf(100), s, RoundingMode.HALF_EVEN);
            payable = amount.setScale(s, RoundingMode.HALF_EVEN).subtract(discountAmount);
        }
        return new Schedule(term.getCode(), invoiceDate, dueRolled, !dueRolled.equals(due), discountRolled,
                discount != null && !discountRolled.equals(discount),
                term.getDiscountPercent() == null ? null : term.getDiscountPercent().stripTrailingZeros().toPlainString(),
                amount, currency, discountAmount, payable, calendarCode == null ? null : calendarCode.toUpperCase(Locale.ROOT));
    }
}
