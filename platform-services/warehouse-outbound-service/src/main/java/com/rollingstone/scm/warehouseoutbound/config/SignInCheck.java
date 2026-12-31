package com.rollingstone.scm.warehouseoutbound.config;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Has this person signed out in another service? Asked at Keycloak when a page is opened, at most every ten seconds, so
 * nobody works on as a person who has left. When the sign-in has ended, the session here ends too and the page asks to
 * sign in. Keycloak being away is not an answer: the session here then stays.
 */
final class SignInCheck extends OncePerRequestFilter {

    private static final String CHECKED = SignInCheck.class.getName() + ".checked";
    private static final long EVERY_MS = 10_000;

    private final OAuth2AuthorizedClientRepository clients;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    SignInCheck(OAuth2AuthorizedClientRepository clients) {
        this.clients = clients;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        return !"GET".equals(req.getMethod()) || !("/".equals(path) || path.startsWith("/ui/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        HttpSession session = req.getSession(false);
        if (session != null && who instanceof OAuth2AuthenticationToken signedIn && isDue(session) && hasEnded(signedIn, req)) {
            session.invalidate();
            SecurityContextHolder.clearContext();
            res.sendRedirect(req.getRequestURI() + (req.getQueryString() == null ? "" : "?" + req.getQueryString()));
            return;
        }
        chain.doFilter(req, res);
    }

    /** True once every ten seconds; signing in counts as the first check. */
    private static boolean isDue(HttpSession session) {
        long last = session.getAttribute(CHECKED) instanceof Long t ? t : session.getCreationTime();
        long now = System.currentTimeMillis();
        if (now - last < EVERY_MS) {
            return false;
        }
        session.setAttribute(CHECKED, now);
        return true;
    }

    private boolean hasEnded(OAuth2AuthenticationToken signedIn, HttpServletRequest req) {
        OAuth2AuthorizedClient client = clients.loadAuthorizedClient(signedIn.getAuthorizedClientRegistrationId(), signedIn, req);
        if (client == null || client.getRefreshToken() == null) {
            return false;
        }
        ClientRegistration keycloak = client.getClientRegistration();
        String login = encode(keycloak.getClientId()) + ":" + encode(keycloak.getClientSecret());
        HttpRequest ask = HttpRequest.newBuilder(URI.create(keycloak.getProviderDetails().getTokenUri())).timeout(Duration.ofSeconds(3))
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(login.getBytes(StandardCharsets.UTF_8)))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=refresh_token&refresh_token=" + encode(client.getRefreshToken().getTokenValue())))
                .build();
        try {
            HttpResponse<String> answer = http.send(ask, HttpResponse.BodyHandlers.ofString());
            return answer.statusCode() == 400 && answer.body().contains("invalid_grant");
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
