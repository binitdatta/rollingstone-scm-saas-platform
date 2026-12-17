package com.rollingstone.scm.customer.catalog.handlers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.change.BusinessAudit;
import com.rollingstone.scm.customer.change.ChangeRecorder;
import com.rollingstone.scm.customer.change.MasterDataService;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.common.security.CurrentActor;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerAccount.CreditStatus;
import com.rollingstone.scm.customer.model.CustomerCreditReview;
import com.rollingstone.scm.customer.model.CustomerCreditReview.Decision;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/**
 * A credit decision on a WHOLESALE or 3PL account, proposed by a credit analyst (the reviewer) and approved by a
 * second person. Approval is what changes the account: APPROVED sets credit APPROVED with the approved limit, HOLD
 * puts credit on HOLD, DECLINED puts it on HOLD with a limit of 0; the account records CreditStatusChanged. A review is a
 * fact: it cannot be edited (reject it and propose a new one), only one can wait per account, and an old review can
 * never be reactivated to bring back an old limit.
 */
@Component
public class CreditReviewHandler extends DetailHandler<CustomerCreditReview, Requests.CreditReviewRequest> {

    private final CustomerCreditReview.Repository repository;
    private final CustomerAccount.Repository accounts;
    private final CustomerRefs refs;
    private final CurrentActor currentActor;
    private final Clock clock;
    private final ChangeRecorder recorder;
    private final CustomerAccountHandler accountHandler;

    public CreditReviewHandler(Lookups lookups, CustomerCreditReview.Repository repository, CustomerAccount.Repository accounts, CustomerRefs refs,
                               CurrentActor currentActor, Clock clock, ChangeRecorder recorder, @Lazy CustomerAccountHandler accountHandler) {
        super(lookups);
        this.repository = repository;
        this.accounts = accounts;
        this.refs = refs;
        this.currentActor = currentActor;
        this.clock = clock;
        this.recorder = recorder;
        this.accountHandler = accountHandler;
    }

    @Override public MasterType type() { return MasterType.CREDIT_REVIEW; }
    @Override public Class<Requests.CreditReviewRequest> requestType() { return Requests.CreditReviewRequest.class; }
    @Override public CustomerCreditReview.Repository repository() { return repository; }

    @Override
    public boolean updatable() {
        return false;
    }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, "A WHOLESALE or 3PL account").fixed(),
                FieldSpec.options("decision", "Decision", List.of("APPROVED", "DECLINED", "HOLD"), null).fixed(),
                FieldSpec.decimal("approvedLimit", "Approved limit", false, "Required for APPROVED, in the account currency").fixed(),
                FieldSpec.text("reason", "Reason", false, "Required for DECLINED and HOLD").fixed());
    }

    @Override
    public CustomerCreditReview create(String tenantId, Requests.CreditReviewRequest r) {
        CustomerAccount account = refs.account(tenantId, r.accountNumber());
        if (CustomerAccountHandler.PREPAID.contains(account.getAccountType())) {
            throw new ApiException.BusinessRule("CREDIT_NOT_APPLICABLE", "Account " + account.getAccountNumber() + " is "
                    + account.getAccountType().db() + ": it pays up front, so it has no credit to review");
        }
        repository.findByTenantIdAndAccountId(tenantId, account.getId()).stream()
                .filter(o -> o.getLifecycleStatus() == Lifecycle.DRAFT).findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("CREDIT_REVIEW_PENDING", "Account " + account.getAccountNumber()
                            + " already has a credit review waiting for approval (#" + o.getId() + "); approve or reject it first");
                });
        Decision decision = Rules.oneOf(r.decision(), Decision.class, "decision");
        String reason = blankToNull(r.reason());
        if (decision == Decision.APPROVED && r.approvedLimit() == null) {
            throw new ApiException.BusinessRule("LIMIT_REQUIRED", "An APPROVED review states the approved credit limit");
        }
        if (decision != Decision.APPROVED && r.approvedLimit() != null) {
            throw new ApiException.BusinessRule("LIMIT_NOT_ALLOWED", "Only an APPROVED review carries a credit limit");
        }
        if (decision != Decision.APPROVED && reason == null) {
            throw new ApiException.BusinessRule("REASON_REQUIRED", "Say why credit is " + (decision == Decision.HOLD ? "put on hold" : "declined"));
        }
        CustomerCreditReview review = new CustomerCreditReview(tenantId);
        review.setAccountId(account.getId());
        review.setDecision(decision);
        review.setApprovedLimit(r.approvedLimit());
        review.setReason(reason);
        review.setReviewedAt(clock.instant());
        review.setReviewerSubject(currentActor.get().auditName());
        return review;
    }

    @Override
    public void apply(CustomerCreditReview review, Requests.CreditReviewRequest r) {
        throw new ApiException.BusinessRule("CREDIT_REVIEW_NOT_UPDATABLE", "A credit review is a decision on record and cannot be"
                + " edited; reject it (or archive it) and propose a new one");
    }

    @Override
    protected void describe(CustomerCreditReview review, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(review.getAccountId()));
        v.put("decision", review.getDecision().name());
        v.put("approvedLimit", Rules.num(review.getApprovedLimit()));
        v.put("reason", review.getReason());
        v.put("reviewedAt", review.getReviewedAt());
        v.put("reviewerSubject", review.getReviewerSubject());
    }

    @Override
    public List<GovernedEntity> parents(CustomerCreditReview review) {
        return List.of(refs.accountById(review.getAccountId()));
    }

    @Override
    public void onActivated(CustomerCreditReview review, String who, Instant now, String comment, boolean reactivation) {
        if (reactivation) {
            throw new ApiException.BusinessRule("CREDIT_REVIEW_NOT_REACTIVATABLE", "An old credit review cannot be brought back:"
                    + " the account's credit would jump to an outdated decision. Propose a new review.");
        }
        CustomerAccount account = refs.accountById(review.getAccountId());
        CreditStatus fromStatus = account.getCreditStatus();
        BigDecimal fromLimit = account.getCreditLimit();
        switch (review.getDecision()) {
            case APPROVED -> {
                account.setCreditStatus(CreditStatus.APPROVED);
                account.setCreditLimit(review.getApprovedLimit());
            }
            case HOLD -> account.setCreditStatus(CreditStatus.HOLD);
            case DECLINED -> {
                account.setCreditStatus(CreditStatus.HOLD);
                account.setCreditLimit(BigDecimal.ZERO);
            }
        }
        if (fromStatus == account.getCreditStatus() && Objects.equals(Rules.num(fromLimit), Rules.num(account.getCreditLimit()))) {
            return;
        }
        account.touch(who, now);
        accounts.saveAndFlush(account);
        Map<String, Object> changes = new LinkedHashMap<>();
        if (fromStatus != account.getCreditStatus()) {
            changes.put("creditStatus", change(fromStatus == null ? null : fromStatus.name(), account.getCreditStatus().name()));
        }
        if (!Objects.equals(Rules.num(fromLimit), Rules.num(account.getCreditLimit()))) {
            changes.put("creditLimit", change(Rules.num(fromLimit), Rules.num(account.getCreditLimit())));
        }
        recorder.record(MasterType.CUSTOMER_ACCOUNT, account, String.valueOf(account.getId()), BusinessAudit.Operation.UPDATE,
                "CreditStatusChanged", changes, "credit review #" + review.getId() + " " + review.getDecision()
                        + (comment == null ? "" : ": " + comment), MasterDataService.redact(accountHandler, accountHandler.view(account)));
    }

    private static Map<String, Object> change(Object from, Object to) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("from", from);
        c.put("to", to);
        return c;
    }

    @Override
    public String summary(CustomerCreditReview review) {
        return refs.accountNumber(review.getAccountId()) + " " + review.getDecision()
                + (review.getApprovedLimit() == null ? "" : " " + Rules.plain(review.getApprovedLimit()));
    }
}
