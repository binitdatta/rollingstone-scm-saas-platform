package com.rollingstone.scm.gateway.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One step of a route's filter chain; filter_config is JSON whose shape depends on the type (see FilterType). */
@Entity
@Table(name = "route_filter")
public class RouteFilter {

    public enum Type { STRIP_PREFIX, REWRITE_PATH, REMOVE_HEADER, REQUEST_SIZE, CIRCUIT_BREAKER, RETRY }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "filter_id")
    private Long filterId;

    @Column(name = "route_id", insertable = false, updatable = false)
    private Long routeId;

    @Column(name = "filter_order", nullable = false)
    private Integer filterOrder;

    @Enumerated(EnumType.STRING)
    @Column(name = "filter_type", nullable = false)
    private Type filterType;

    @Column(name = "filter_config", nullable = false, columnDefinition = "json")
    private String filterConfig;

    protected RouteFilter() {
    }

    public RouteFilter(int filterOrder, Type filterType, String filterConfig) {
        this.filterOrder = filterOrder;
        this.filterType = filterType;
        this.filterConfig = filterConfig;
    }

    public Long getFilterId() { return filterId; }
    public Long getRouteId() { return routeId; }
    public int getFilterOrder() { return filterOrder; }
    public Type getFilterType() { return filterType; }
    public String getFilterConfig() { return filterConfig; }
}
