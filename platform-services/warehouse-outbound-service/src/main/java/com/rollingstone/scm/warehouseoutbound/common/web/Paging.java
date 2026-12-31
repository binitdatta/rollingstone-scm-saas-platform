package com.rollingstone.scm.warehouseoutbound.common.web;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;

/**
 * Bounded paging. Clients cannot ask for unbounded pages (a classic way to take a service down) and cannot sort by
 * arbitrary columns (which would let them probe unindexed fields); each endpoint picks a fixed, indexed order.
 */
public final class Paging {

    public static final int MAX_SIZE = 100;

    private Paging() {
    }

    public static PageRequest of(int page, int size, Sort sort) {
        if (page < 0) {
            throw new ApiException.BadRequest("INVALID_PAGE", "page must be >= 0");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new ApiException.BadRequest("INVALID_PAGE_SIZE", "size must be between 1 and " + MAX_SIZE);
        }
        if (page > Integer.MAX_VALUE / size) { // more rows than any query can skip
            throw new ApiException.BadRequest("INVALID_PAGE", "page is too large");
        }
        return PageRequest.of(page, size, sort);
    }
}
