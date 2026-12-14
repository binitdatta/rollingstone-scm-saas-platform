package com.rollingstone.scm.platform.placement;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.placement.PlacementService.PlacementRequest;
import com.rollingstone.scm.platform.placement.PlacementService.PlacementResponse;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/data-placements")
@Tag(name = "Data placement", description = "Where each tenant's data lives per service (platform staff only)")
public class PlacementController {

    private final PlacementService placements;

    public PlacementController(PlacementService placements) {
        this.placements = placements;
    }

    @GetMapping
    public List<PlacementResponse> list(@PathVariable String tenantId) {
        return placements.list(tenantId);
    }

    @PutMapping("/{serviceCode}")
    public PlacementResponse put(@PathVariable String tenantId, @PathVariable String serviceCode,
                                 @Valid @RequestBody PlacementRequest request) {
        return placements.put(tenantId, serviceCode, request);
    }
}
