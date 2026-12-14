package com.rollingstone.scm.audit.governance;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.audit.governance.GovernanceDtos.ChangePolicyState;
import com.rollingstone.scm.audit.governance.GovernanceDtos.CreateHold;
import com.rollingstone.scm.audit.governance.GovernanceDtos.CreatePolicy;
import com.rollingstone.scm.audit.governance.GovernanceDtos.HoldView;
import com.rollingstone.scm.audit.governance.GovernanceDtos.PolicyView;
import com.rollingstone.scm.audit.governance.GovernanceDtos.PreviewRow;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Retention and legal holds")
public class GovernanceController {

    private final GovernanceService governance;

    public GovernanceController(GovernanceService governance) {
        this.governance = governance;
    }

    @GetMapping("/api/v1/retention-policies")
    @Operation(summary = "Retention policies visible to the caller")
    public List<PolicyView> policies() {
        return governance.listPolicies();
    }

    @PostMapping("/api/v1/retention-policies")
    @Operation(summary = "Create a retention policy (security-admin / platform-admin, platform scope)")
    public ResponseEntity<PolicyView> createPolicy(@Valid @RequestBody CreatePolicy body) {
        PolicyView created = governance.createPolicy(body);
        return ResponseEntity.created(URI.create("/api/v1/retention-policies/" + created.policyCode())).body(created);
    }

    @PatchMapping("/api/v1/retention-policies/{policyCode}")
    @Operation(summary = "Enable or disable a retention policy")
    public PolicyView changePolicy(@PathVariable String policyCode, @Valid @RequestBody ChangePolicyState body) {
        return governance.setPolicyEnabled(policyCode, body.enabled());
    }

    @GetMapping("/api/v1/retention-policies/preview")
    @Operation(summary = "Dry run: events past their online retention, and how many legal holds protect")
    public List<PreviewRow> preview() {
        return governance.preview();
    }

    @GetMapping("/api/v1/legal-holds")
    @Operation(summary = "Legal holds visible to the caller")
    public List<HoldView> holds() {
        return governance.listHolds();
    }

    @PostMapping("/api/v1/legal-holds")
    @Operation(summary = "Place a legal hold (security-admin / platform-admin, platform scope)")
    public ResponseEntity<HoldView> createHold(@Valid @RequestBody CreateHold body) {
        HoldView created = governance.createHold(body);
        return ResponseEntity.created(URI.create("/api/v1/legal-holds/" + created.holdCode())).body(created);
    }

    @PostMapping("/api/v1/legal-holds/{holdCode}/release")
    @Operation(summary = "Release a legal hold - must be a different person than the one who placed it")
    public HoldView release(@PathVariable String holdCode) {
        return governance.releaseHold(holdCode);
    }
}
