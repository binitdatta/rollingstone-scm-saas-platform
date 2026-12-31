package com.rollingstone.scm.audit.config;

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
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.XXssProtectionHeaderWriter;

import com.rollingstone.scm.audit.common.security.Roles;
import com.rollingstone.scm.audit.common.web.CorrelationIdFilter;
import com.rollingstone.scm.audit.query.SelfAudit;

/**
 * Three independent filter chains, evaluated in order:
 * <ol>
 *   <li><b>/api/** and /actuator/**</b> - stateless OAuth2 resource server. Every request carries a Keycloak access
 *       token; issuer, signature, expiry and audience ({@code scm-audit-service}) are validated. No session, no
 *       CSRF (there is no cookie for a forged request to ride on).</li>
 *   <li><b>/swagger-ui, /v3/api-docs</b> - public documentation. The endpoints it describes still need tokens.</li>
 *   <li><b>Everything else</b> - the Thymeleaf UI: OIDC authorization-code login with PKCE, server-side session,
 *       CSRF protection, strict Content-Security-Policy and RP-initiated logout at Keycloak.</li>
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
    @Order(1)
    SecurityFilterChain apiChain(HttpSecurity http, SelfAudit selfAudit) throws Exception {
        http.securityMatcher("/api/**", "/actuator/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/actuator/**").hasAnyRole(Roles.PLATFORM_ADMIN, Roles.SECURITY_ADMIN)
                        // Layer 1 (URL), mirroring the matrix in Roles. Refused here, before any body is parsed.
                        // Layer 2 (@PreAuthorize) and layer 3 (AuditAccessPolicy: tenant scope, RESTRICTED) still apply.
                        .requestMatchers(HttpMethod.POST, "/api/v1/audit-events").hasRole(Roles.AUDIT_WRITER)
                        .requestMatchers(HttpMethod.GET, "/api/v1/audit-events", "/api/v1/audit-events/**")
                        .hasAnyRole(Roles.AUDITOR, Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN, Roles.TENANT_ADMIN)
                        .requestMatchers("/api/v1/exports", "/api/v1/exports/**")
                        .hasAnyRole(Roles.AUDITOR, Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN)
                        .requestMatchers(HttpMethod.GET, "/api/v1/retention-policies/preview")
                        .hasAnyRole(Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN)
                        .requestMatchers(HttpMethod.GET, "/api/v1/retention-policies", "/api/v1/legal-holds")
                        .hasAnyRole(Roles.AUDITOR, Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN, Roles.TENANT_ADMIN)
                        .requestMatchers("/api/v1/retention-policies/**", "/api/v1/legal-holds/**")
                        .hasAnyRole(Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN)
                        .requestMatchers(HttpMethod.GET, "/api/v1/ingestion/**")
                        .hasAnyRole(Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN, Roles.PLATFORM_SUPPORT)
                        .requestMatchers("/api/v1/ingestion/**").hasAnyRole(Roles.SECURITY_ADMIN, Roles.PLATFORM_ADMIN)
                        .requestMatchers("/api/v1/me").authenticated()
                        .requestMatchers("/api/**").denyAll()
                        .anyRequest().authenticated())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(req, res, 401, "AUTHENTICATION_REQUIRED",
                                "A valid bearer access token issued by the rollingstone-scm realm is required"))
                        .accessDeniedHandler((req, res, ex) -> {
                            selfAudit.accessDenied(req, "ACCESS_DENIED"); // SEC-015: refusals are evidence too
                            writeProblem(req, res, 403, "ACCESS_DENIED", "You are not allowed to perform this operation");
                        }))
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
        logout.setPostLogoutRedirectUri("{baseUrl}/");
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/css/**", "/js/**", "/img/**", "/favicon.ico", "/favicon.svg", "/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2Login(login -> login
                        .loginPage("/oauth2/authorization/keycloak")
                        .defaultSuccessUrl("/ui/dashboard", false)
                        .userInfoEndpoint(ui -> ui.userAuthoritiesMapper(oidcRolesMapper())))
                .logout(l -> l.logoutSuccessHandler(SessionEnded.logout(clients, logout)).invalidateHttpSession(true).deleteCookies("SCM_AUDIT_SESSION"))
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
                {"type":"https://errors.rollingstone-scm.example/audit/%s","title":"%s","status":%d,"detail":"%s",\
                "instance":"%s","errorCode":"%s","correlationId":"%s","timestamp":"%s"}"""
                .formatted(code.toLowerCase().replace('_', '-'), status == 401 ? "Unauthorized" : "Forbidden", status, detail,
                        req.getRequestURI().replace("\"", ""), code, CorrelationIdFilter.current(), Instant.now());
        res.getWriter().write(body);
    }
}
