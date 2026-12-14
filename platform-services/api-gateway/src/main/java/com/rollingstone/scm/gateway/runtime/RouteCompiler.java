package com.rollingstone.scm.gateway.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.CircuitBreakerFilterFunctions;
import org.springframework.cloud.gateway.server.mvc.filter.RetryFilterFunctions;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/**
 * Turns a snapshot into executable routes, using Spring Cloud Gateway (Server WebMVC) filter functions for the
 * route_filter types. The same code validates a working copy before it can become a revision, so anything that was
 * accepted as a revision also compiles at runtime.
 */
@Component
public class RouteCompiler {

    public static final Pattern HOST_PATTERN = Pattern.compile("^(\\*\\.)?[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*$");
    private static final Pattern BREAKER_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern HEADER_NAME = Pattern.compile("^[A-Za-z0-9-]{1,64}$");

    private final UpstreamRegistry upstreams;

    public RouteCompiler(UpstreamRegistry upstreams) {
        this.upstreams = upstreams;
    }

    public CompiledTenant compile(TenantGatewayConfig.Status status, long revisionNo, Snapshot s) {
        List<CompiledTenant.CompiledRoute> routes = new ArrayList<>();
        s.routes().stream().sorted(Comparator.comparingInt(Snapshot.Route::order).thenComparing(Snapshot.Route::code))
                .forEach(r -> routes.add(new CompiledTenant.CompiledRoute(r, PathPatternParser.defaultInstance.parse(r.pathPattern()),
                        hostRegex(r.hostPattern()), handler(r))));
        Map<Long, Snapshot.RateLimit> limits = new LinkedHashMap<>();
        s.rateLimits().forEach(l -> limits.put(l.id(), l));
        List<CompiledTenant.CompiledRule> rules = s.networkRules().stream()
                .sorted(Comparator.comparingInt(Snapshot.NetworkRule::priority).reversed().thenComparingLong(Snapshot.NetworkRule::id))
                .map(r -> new CompiledTenant.CompiledRule(r, Cidr.parse(r.cidr()))).toList();
        return new CompiledTenant(s.tenantId(), s.tenantCode(), status, revisionNo, s, List.copyOf(routes), Map.copyOf(limits), rules);
    }

    /** Filters wrap the upstream call in filter_order: the first filter sees the request first. */
    private HandlerFunction<ServerResponse> handler(Snapshot.Route route) {
        HandlerFunction<ServerResponse> handler = request -> upstreams.forward(route.serviceId(), request);
        List<Snapshot.Filter> filters = route.filters();
        for (int i = filters.size() - 1; i >= 0; i--) {
            handler = filter(filters.get(i)).apply(handler);
        }
        return handler;
    }

    static HandlerFilterFunction<ServerResponse, ServerResponse> filter(Snapshot.Filter f) {
        Map<String, Object> c = f.config() == null ? Map.of() : f.config();
        return switch (f.type()) {
            case "STRIP_PREFIX" -> before(BeforeFilterFunctions.stripPrefix(intValue(c, "parts", 1, 10)));
            case "REWRITE_PATH" -> {
                String regexp = text(c, "regexp");
                Pattern.compile(regexp);
                yield before(BeforeFilterFunctions.rewritePath(regexp, text(c, "replacement")));
            }
            case "REMOVE_HEADER" -> {
                String name = text(c, "name");
                require(HEADER_NAME.matcher(name).matches(), "name must be a header name");
                yield before(BeforeFilterFunctions.removeRequestHeader(name));
            }
            case "REQUEST_SIZE" -> {
                DataSize size = DataSize.parse(text(c, "maxSize"));
                require(size.toBytes() > 0 && size.toMegabytes() <= 100, "maxSize must be between 1B and 100MB");
                yield before(BeforeFilterFunctions.requestSize(size));
            }
            case "CIRCUIT_BREAKER" -> {
                String id = text(c, "id");
                require(BREAKER_ID.matcher(id).matches(), "id must be 1-64 letters, digits, '.', '_' or '-'");
                yield CircuitBreakerFilterFunctions.circuitBreaker(id);
            }
            case "RETRY" -> RetryFilterFunctions.retry(intValue(c, "retries", 1, 5));
            default -> throw new IllegalArgumentException("Unknown filter type " + f.type());
        };
    }

    /** Throws IllegalArgumentException with a readable message if the filter cannot be built. */
    public static void validateFilter(Snapshot.Filter f) {
        try {
            filter(f);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("regexp is not a valid regular expression: " + e.getDescription());
        } catch (IllegalStateException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    public static PathPattern parsePath(String pattern) {
        return PathPatternParser.defaultInstance.parse(pattern);
    }

    static Pattern hostRegex(String hostPattern) {
        if (hostPattern == null || hostPattern.isBlank()) {
            return null;
        }
        String regex = hostPattern.startsWith("*.")
                ? "[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*" + Pattern.quote(hostPattern.substring(1))
                : Pattern.quote(hostPattern);
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
    }

    private static HandlerFilterFunction<ServerResponse, ServerResponse> before(Function<ServerRequest, ServerRequest> f) {
        return HandlerFilterFunction.ofRequestProcessor(f::apply);
    }

    private static String text(Map<String, Object> c, String key) {
        Object v = c.get(key);
        require(v instanceof String s && !s.isBlank(), key + " is required (text)");
        return (String) v;
    }

    private static int intValue(Map<String, Object> c, String key, int min, int max) {
        Object v = c.get(key);
        require(v instanceof Number, key + " is required (a number " + min + "-" + max + ")");
        int i = ((Number) v).intValue();
        require(i >= min && i <= max, key + " must be " + min + "-" + max);
        return i;
    }

    private static void require(boolean ok, String message) {
        if (!ok) {
            throw new IllegalArgumentException(message);
        }
    }
}
