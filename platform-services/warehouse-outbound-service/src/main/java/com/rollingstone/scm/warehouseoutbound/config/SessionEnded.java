package com.rollingstone.scm.warehouseoutbound.config;

import java.io.IOException;
import java.net.URI;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.util.UrlUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * What a person gets who presses a button on a page whose session has ended (30 idle minutes, or a restart of this
 * service) or was replaced by a new sign-in: signing out still works, and any other form says that the page is out of
 * date instead of "you need another role".
 */
final class SessionEnded {

    private SessionEnded() { }

    /** Without a session there is no ID token to show Keycloak, so Keycloak asks "Do you want to log out?" and comes back. */
    static LogoutSuccessHandler logout(ClientRegistrationRepository clients, LogoutSuccessHandler withSession) {
        return (req, res, auth) -> {
            if (auth != null && auth.getPrincipal() instanceof OidcUser) {
                withSession.onLogoutSuccess(req, res, auth);
            } else {
                endKeycloakSession(clients, req, res);
            }
        };
    }

    private static void endKeycloakSession(ClientRegistrationRepository clients, HttpServletRequest req, HttpServletResponse res)
            throws IOException {
        var keycloak = clients.findByRegistrationId("keycloak");
        Object endpoint = keycloak.getProviderDetails().getConfigurationMetadata().get("end_session_endpoint");
        String home = UriComponentsBuilder.fromUriString(UrlUtils.buildFullRequestUrl(req)).replacePath(req.getContextPath() + "/")
                .replaceQuery(null).build().toUriString();
        res.sendRedirect(endpoint == null ? home : UriComponentsBuilder.fromUriString(endpoint.toString())
                .queryParam("client_id", "{client}").queryParam("post_logout_redirect_uri", "{home}")
                .encode().buildAndExpand(keycloak.getClientId(), home).toUriString());
    }

    /** Chrome applies form-action to redirects too: without Keycloak's address in it, the Sign out button does nothing. */
    static String allowSignOut(String csp, ClientRegistrationRepository clients) {
        Object endpoint = clients.findByRegistrationId("keycloak").getProviderDetails().getConfigurationMetadata().get("end_session_endpoint");
        if (endpoint == null) {
            return csp;
        }
        URI keycloak = URI.create(endpoint.toString());
        return csp.replace("form-action 'self'", "form-action 'self' " + keycloak.getScheme() + "://" + keycloak.getRawAuthority());
    }

    /** Marks a refused form for error.html: {@code pageExpired}, and {@code backTo}, the page to open again. */
    static AccessDeniedHandler accessDenied() {
        AccessDeniedHandlerImpl standard = new AccessDeniedHandlerImpl();
        return (req, res, ex) -> {
            if (ex instanceof CsrfException) {
                req.setAttribute("pageExpired", true);
                req.setAttribute("backTo", backTo(req));
            }
            standard.handle(req, res, ex);
        };
    }

    /** The page of this service that the form was on, else the dashboard. */
    private static String backTo(HttpServletRequest req) {
        try {
            URI from = URI.create(String.valueOf(req.getHeader("Referer")));
            if (req.getServerName().equals(from.getHost()) && req.getServerPort() == from.getPort()
                    && from.getRawPath().startsWith("/ui/")) {
                return from.getRawPath() + (from.getRawQuery() == null ? "" : "?" + from.getRawQuery());
            }
        } catch (IllegalArgumentException e) {
            // not an address: the dashboard will do
        }
        return "/ui/dashboard";
    }
}
