package com.rollingstone.scm.gateway.runtime;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.RequestHttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.ResponseHttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.handler.ClientHttpRequestFactoryProxyExchange;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import com.rollingstone.scm.gateway.model.UpstreamService;

/**
 * The live upstream registry. Every upstream gets its own HTTP client with its own connect and response timeouts,
 * wrapped in Spring Cloud Gateway's proxy handler (which strips hop-by-hop headers and adds X-Forwarded-*).
 */
@Component
public class UpstreamRegistry {

    public record Upstream(long serviceId, String code, URI target, boolean enabled, long rowVersion,
                           ProxyExchangeHandlerFunction proxy) {
    }

    private final ObjectProvider<RequestHttpHeadersFilter> requestFilters;
    private final ObjectProvider<ResponseHttpHeadersFilter> responseFilters;
    private final GatewayMvcProperties gatewayProperties;
    private final ApplicationContext context;
    private volatile Map<Long, Upstream> upstreams = Map.of();

    public UpstreamRegistry(ObjectProvider<RequestHttpHeadersFilter> requestFilters,
                            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
                            GatewayMvcProperties gatewayProperties, ApplicationContext context) {
        this.requestFilters = requestFilters;
        this.responseFilters = responseFilters;
        this.gatewayProperties = gatewayProperties;
        this.context = context;
    }

    /** Rebuilds only the clients whose row changed. */
    void refresh(List<UpstreamService> rows) {
        Map<Long, Upstream> current = upstreams;
        Map<Long, Upstream> next = new HashMap<>();
        for (UpstreamService row : rows) {
            Upstream existing = current.get(row.getServiceId());
            next.put(row.getServiceId(), existing != null && existing.rowVersion() == row.version() ? existing : build(row));
        }
        upstreams = Map.copyOf(next);
    }

    public Map<Long, Upstream> all() {
        return upstreams;
    }

    ServerResponse forward(long serviceId, ServerRequest request) throws Exception {
        Upstream u = upstreams.get(serviceId);
        if (u == null || !u.enabled()) {
            throw GatewayRejection.upstream(503, "UPSTREAM_DISABLED", "The service behind this route is currently disabled");
        }
        MvcUtils.setRequestUrl(request, u.target());
        return u.proxy().handle(request);
    }

    private Upstream build(UpstreamService row) {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofMillis(row.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofMillis(row.getResponseTimeoutMs()));
        ProxyExchangeHandlerFunction proxy = new ProxyExchangeHandlerFunction(
                new ClientHttpRequestFactoryProxyExchange(factory, gatewayProperties), requestFilters, responseFilters);
        proxy.onApplicationEvent(new ContextRefreshedEvent(context)); // loads the header filters
        return new Upstream(row.getServiceId(), row.getServiceCode(), URI.create(row.getTargetUri()), row.isEnabled(),
                row.version(), proxy);
    }
}
