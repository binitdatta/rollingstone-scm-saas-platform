package com.rollingstone.scm.platform.outbox;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.common.web.PageResponse;
import com.rollingstone.scm.platform.common.web.Paging;
import com.rollingstone.scm.platform.outbox.OutboxQueryService.OutboxEventView;
import com.rollingstone.scm.platform.outbox.OutboxQueryService.OutboxStats;

import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.data.domain.Sort;

@RestController
@RequestMapping("/api/v1/outbox")
@Tag(name = "Outbox operations", description = "Event publication monitoring and re-drive (platform staff)")
public class OutboxController {

    private final OutboxQueryService outbox;

    public OutboxController(OutboxQueryService outbox) {
        this.outbox = outbox;
    }

    @GetMapping("/events")
    public PageResponse<OutboxEventView> events(@RequestParam(required = false) OutboxEvent.Status status,
                                                @RequestParam(required = false) String tenantId,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(outbox.search(status, tenantId, Paging.of(page, size, Sort.unsorted())), e -> e);
    }

    @GetMapping("/events/{eventId}")
    public OutboxEventView event(@PathVariable String eventId) {
        return outbox.get(eventId);
    }

    @GetMapping("/stats")
    public OutboxStats stats() {
        return outbox.stats();
    }

    @PostMapping("/events/{eventId}/retry")
    public OutboxEventView retry(@PathVariable String eventId) {
        return outbox.retry(eventId);
    }
}
