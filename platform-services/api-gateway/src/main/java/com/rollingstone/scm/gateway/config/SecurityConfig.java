package com.rollingstone.scm.gateway.config;

import java.io.IOException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.XXssProtectionHeaderWriter;

import com.rollingstone.scm.gateway.common.security.Roles;
import com.rollingstone.scm.gateway.runtime.RuntimeRegistry;
import com.rollingstone.scm.gateway.common.web.CorrelationIdFilter;

/**
 * Four independent filter chains, evaluated in order:
 * <ol>
 *   <li><b>/api/**</b> - proxied traffic. Stateless bearer tokens from any issuer that some tenant trusts in its
 *       PUBLISHED configuration (multi-issuer). Which tenant, audience, route, consumer, scope and rate limit apply is
 *       decided afterwards by {@link com.rollingstone.scm.gateway.runtime.GatewayHandler}.</li>
 *   <li><b>/gateway/api/** and /actuator/**</b> - the gateway's own management API: Keycloak tokens for audience
 *       {@code scm-api-gateway}, roles from the {@code roles} claim.</li>
 *   <li><b>/swagger-ui, /v3/api-docs</b> - public documentation.</li>
 *   <li><b>Everything else</b> - the Thymeleaf UI and /bff/** (browser calls through the gateway with the login
 *       session): OIDC code flow with PKCE, server-side session, CSRF, strict CSP, RP-initiated logout.</li>
 * </ol>
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    static final String CSP = String.join("; ",
            "default-src 'self'",
            "script-src 'self' https://cdn.jsdelivr.net",
            "style-src 'self' https://cdn.jsdelivr.net https://fonts.googleapis.com",
            "font-src 'self' https://cdn.jsdelivr.net https://fonts.gstatic.com",
            "img-src 'self' data:",
            "connect-src 'self'",
            "frame-ancestors 'none'",
            "form-action 'self'",
            "base-uri 'self'",
            "object-src 'none'");

    @Bean
    @Order(0)
    SecurityFilterChain proxyChain(HttpSecurity http, RuntimeRegistry registry, CorsConfigurationSource gatewayCors) throws Exception {
        JwtIssuerAuthenticationManagerResolver issuers = JwtIssuerAuthenticationManagerResolver.fromTrustedIssuers(registry::isTrustedIssuer);
        http.securityMatcher("/api/**")
                .authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.OPTIONS, "/api/**").permitAll()
                        .anyRequest().authenticated())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .cors(c -> c.configurationSource(gatewayCors))
                .oauth2ResourceServer(rs -> rs
                        .authenticationManagerResolver(issuers)
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(req, res, 401, "AUTHENTICATION_REQUIRED",
                                "A valid bearer access token from an issuer trusted by your tenant is required")))
                .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'")));
        return http.build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain managementChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/gateway/api/**", "/actuator/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/actuator/**").hasRole(Roles.PLATFORM_ADMIN)
                        // Layer 1 (URL). Layer 2 is @PreAuthorize on each method, layer 3 the tenant scope check.
                        .requestMatchers("/gateway/api/v1/me").authenticated()
                        .requestMatchers(HttpMethod.GET, "/gateway/api/v1/**").hasAnyRole(Roles.PLATFORM_ADMIN,
                                Roles.INTEGRATION_ADMIN, Roles.SECURITY_ADMIN, Roles.PLATFORM_SUPPORT, Roles.TENANT_ADMIN)
                        .requestMatchers("/gateway/api/v1/**").hasAnyRole(Roles.PLATFORM_ADMIN, Roles.INTEGRATION_ADMIN,
                                Roles.SECURITY_ADMIN)
                        .anyRequest().denyAll())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(req, res, 401, "AUTHENTICATION_REQUIRED",
                                "A valid bearer access token issued by the rollingstone-scm realm is required"))
                        .accessDeniedHandler((req, res, ex) -> writeProblem(req, res, 403, "ACCESS_DENIED",
                                "You are not allowed to perform this operation")))
                .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'")));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain apiDocsChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable());
        return http.build();
    }

    /** The tokens of a sign-in belong to that browser session, not to everybody signed in under the same name. */
    @Bean
    OAuth2AuthorizedClientRepository authorizedClientRepository() {
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    @Bean
    @Order(3)
    SecurityFilterChain uiChain(HttpSecurity http, ClientRegistrationRepository clients, OAuth2AuthorizedClientRepository signIns) throws Exception {
        OidcClientInitiatedLogoutSuccessHandler logout = new OidcClientInitiatedLogoutSuccessHandler(clients);
        LoginUrlAuthenticationEntryPoint keycloakLogin = new LoginUrlAuthenticationEntryPoint("/oauth2/authorization/keycloak");
        logout.setPostLogoutRedirectUri("{baseUrl}/");
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/css/**", "/js/**", "/img/**", "/favicon.ico", "/favicon.svg", "/error").permitAll()
                        .anyRequest().authenticated())
                // /bff/** is proxied: a missing session gets a 401 problem, not a redirect to a login page.
                .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> {
                    if (req.getRequestURI().startsWith("/bff/")) {
                        writeProblem(req, res, 401, "AUTHENTICATION_REQUIRED", "Sign in to the gateway first");
                    } else {
                        keycloakLogin.commence(req, res, ex);
                    }
                }))
                .oauth2Login(login -> login
                        .loginPage("/oauth2/authorization/keycloak")
                        .defaultSuccessUrl("/ui/dashboard", false)
                        .userInfoEndpoint(ui -> ui.userAuthoritiesMapper(oidcRolesMapper())))
                .logout(l -> l.logoutSuccessHandler(SessionEnded.logout(clients, logout)).invalidateHttpSession(true).deleteCookies("SCM_GATEWAY_SESSION"))
                // The session cookie is SameSite=Lax, so another site cannot sign a person out; a page of an ended session can.
                .csrf(csrf -> csrf.ignoringRequestMatchers("/logout"))
                .exceptionHandling(e -> e.accessDeniedHandler(SessionEnded.accessDenied()))
                .addFilterBefore(new SignInCheck(signIns), AuthorizationFilter.class)
                .sessionManagement(s -> s.sessionFixation(f -> f.changeSessionId()))
                .headers(h -> h
                        .contentSecurityPolicy(csp -> csp.policyDirectives(SessionEnded.allowSignOut(CSP, clients)))
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .xssProtection(x -> x.headerValue(XXssProtectionHeaderWriter.HeaderValue.DISABLED))
                        .frameOptions(f -> f.deny()));
        return http.build();
    }

    /** Bearer token -> authorities: flat {@code roles} claim to ROLE_*, plus the default SCOPE_* authorities. */
    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter((Jwt jwt) -> {
            Set<GrantedAuthority> authorities = new HashSet<>(scopes.convert(jwt));
            authorities.addAll(Roles.toAuthorities(jwt.getClaimAsStringList("roles")));
            return authorities;
        });
        converter.setPrincipalClaimName("sub");
        return converter;
    }

    /** Browser login -> authorities: the same {@code roles} claim, read from the validated ID token. */
    @Bean
    GrantedAuthoritiesMapper oidcRolesMapper() {
        return (Collection<? extends GrantedAuthority> authorities) -> {
            Set<GrantedAuthority> mapped = new HashSet<>(authorities);
            authorities.stream().filter(OidcUserAuthority.class::isInstance).map(OidcUserAuthority.class::cast)
                    .forEach(oidc -> {
                        Object roles = oidc.getIdToken().getClaims().get("roles");
                        if (roles instanceof Collection<?> c) {
                            mapped.addAll(Roles.toAuthorities(c.stream().map(Object::toString).toList()));
                        }
                    });
            return mapped;
        };
    }

    private static void writeProblem(HttpServletRequest req, HttpServletResponse res, int status, String code, String detail)
            throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (status == 401) {
            res.setHeader("WWW-Authenticate", "Bearer realm=\"rollingstone-scm\"");
        }
        String body = """
                {"type":"https://errors.rollingstone-scm.example/gateway/%s","title":"%s","status":%d,"detail":"%s",\
                "instance":"%s","errorCode":"%s","correlationId":"%s","timestamp":"%s"}"""
                .formatted(code.toLowerCase().replace('_', '-'), status == 401 ? "Unauthorized" : "Forbidden", status, detail,
                        req.getRequestURI().replace("\"", ""), code, CorrelationIdFilter.current(), Instant.now());
        res.getWriter().write(body);
    }
}
