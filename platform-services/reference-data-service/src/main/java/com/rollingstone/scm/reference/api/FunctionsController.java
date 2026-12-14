package com.rollingstone.scm.reference.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.reference.catalog.HandlerRegistry;
import com.rollingstone.scm.reference.common.web.ETags;
import com.rollingstone.scm.reference.functions.CalendarService;
import com.rollingstone.scm.reference.functions.ExternalIdService;
import com.rollingstone.scm.reference.functions.FxService;
import com.rollingstone.scm.reference.functions.PaymentTermService;
import com.rollingstone.scm.reference.functions.UomConversionService;
import com.rollingstone.scm.reference.functions.ValidationService;
import com.rollingstone.scm.reference.tenant.TenantContext;

/** What other services call reference data FOR: conversions, calendar arithmetic, due dates, validation, id mapping. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Conversions, working days, payment schedules, reference validation, external ids")
public class FunctionsController {

    public record ExceptionRequest(@NotNull LocalDate date, Boolean workingDay, @NotBlank @Size(max = 255) String reason) {
    }

    private final UomConversionService uom;
    private final FxService fx;
    private final CalendarService calendars;
    private final PaymentTermService paymentTerms;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(UomConversionService uom, FxService fx, CalendarService calendars, PaymentTermService paymentTerms,
                               ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.uom = uom;
        this.fx = fx;
        this.calendars = calendars;
        this.paymentTerms = paymentTerms;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/units-of-measure/convert")
    @Operation(summary = "Convert a quantity between units of the same dimension (exact factors, rounded to the target unit)")
    public UomConversionService.Result convertQuantity(@RequestParam String from, @RequestParam String to, @RequestParam BigDecimal quantity,
                                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return uom.convert(tenant, from, to, quantity);
    }

    @GetMapping("/exchange-rates/convert")
    @Operation(summary = "Convert money with the rate in force at a time (direct, inverse or triangulated), rounded to the target currency")
    public FxService.Result convertMoney(@RequestParam String from, @RequestParam String to, @RequestParam BigDecimal amount,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at,
                                         @RequestParam(required = false) String rateType,
                                         @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return fx.convert(tenant, from, to, amount, at, rateType);
    }

    @GetMapping("/business-calendars/{code}/schedule")
    @Operation(summary = "A calendar's working week and its holidays / extra working days")
    public CalendarService.Schedule schedule(@PathVariable String code,
                                             @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return calendars.schedule(tenant, code);
    }

    @GetMapping("/business-calendars/{code}/working-days")
    @Operation(summary = "Working days between two dates (inclusive, at most 366 days)")
    public CalendarService.WorkingDays workingDays(@PathVariable String code, @RequestParam LocalDate from, @RequestParam LocalDate to,
                                                   @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return calendars.workingDays(tenant, code, from, to);
    }

    @GetMapping("/business-calendars/{code}/add-working-days")
    @Operation(summary = "The date N working days after (or before, if negative) a date; 0 = that date or the next working day")
    public CalendarService.Shift addWorkingDays(@PathVariable String code, @RequestParam LocalDate date, @RequestParam int days,
                                                @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return calendars.addWorkingDays(tenant, code, date, days);
    }

    @PutMapping("/business-calendars/{code}/weekdays")
    @Operation(summary = "Set working weekdays, e.g. {\"6\": true} opens Saturdays (ISO 1 = Monday). If-Match required")
    public CalendarService.Schedule setWeekdays(@PathVariable String code, @RequestBody Map<Integer, Boolean> pattern,
                                                @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return calendars.setWeekdays(tenant, code, ETags.optionalVersion(ifMatch), pattern);
    }

    @PostMapping("/business-calendars/{code}/exceptions")
    @Operation(summary = "Add a holiday (workingDay false, the default) or an extra working day")
    public ResponseEntity<CalendarService.Schedule> addException(@PathVariable String code, @Valid @RequestBody ExceptionRequest body,
                                                                 @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                                 @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return ResponseEntity.status(HttpStatus.CREATED).body(calendars.addException(tenant, code, ETags.optionalVersion(ifMatch),
                body.date(), Boolean.TRUE.equals(body.workingDay()), body.reason()));
    }

    @DeleteMapping("/business-calendars/{code}/exceptions/{date}")
    @Operation(summary = "Remove a holiday / extra working day (it is archived, not deleted)")
    public CalendarService.Schedule removeException(@PathVariable String code, @PathVariable LocalDate date,
                                                    @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                    @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return calendars.removeException(tenant, code, ETags.optionalVersion(ifMatch), date);
    }

    @GetMapping("/payment-terms/{code}/schedule")
    @Operation(summary = "Due date and early-payment discount of an invoice; with calendar, non-working days roll forward")
    public PaymentTermService.Schedule paymentSchedule(@PathVariable String code, @RequestParam LocalDate invoiceDate,
                                                       @RequestParam(required = false) BigDecimal amount,
                                                       @RequestParam(required = false) String currency,
                                                       @RequestParam(required = false) String calendar,
                                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return paymentTerms.schedule(tenant, code, invoiceDate, amount, currency, calendar);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (for other services before they store references)")
    public ValidationService.Response validate(@Valid @RequestBody ValidationService.Request body,
                                               @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return validation.validate(tenant, body);
    }

    @PostMapping("/external-identifiers")
    @Operation(summary = "Link a record to its id in an external system")
    public ResponseEntity<ExternalIdService.Link> link(@Valid @RequestBody ExternalIdService.LinkRequest body,
                                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return ResponseEntity.status(HttpStatus.CREATED).body(externalIds.link(tenant, body));
    }

    @GetMapping("/external-identifiers/resolve")
    @Operation(summary = "Which record does this external id mean?")
    public Map<String, Object> resolve(@RequestParam String entityType, @RequestParam String sourceSystem, @RequestParam String externalId,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return externalIds.resolve(tenant, entityType, sourceSystem, externalId);
    }

    @DeleteMapping("/external-identifiers")
    @Operation(summary = "Remove a link to an external id")
    public ResponseEntity<Void> unlink(@RequestParam String entityType, @RequestParam String sourceSystem, @RequestParam String externalId,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        externalIds.unlink(tenant, entityType, sourceSystem, externalId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{collection}/{key}/external-identifiers")
    @Operation(summary = "External ids linked to a record")
    public List<ExternalIdService.Link> links(@PathVariable String collection, @PathVariable String key,
                                              @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return externalIds.list(tenant, handlers.byPath(collection), key);
    }
}
