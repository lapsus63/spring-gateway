package com.infovergne.restgw.solaredge;

import com.infovergne.restgw.api.HttpClientApi;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.http.HttpStatus;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

@Component
@ConditionalOnExpression("!'${project.solaredge.client-id:}'.isEmpty() && !'${project.solaredge.client-secret:}'.isEmpty() && !'${project.solaredge.oauth.redirect-uri:}'.isEmpty()")
public class SolarEdgeOAuthService {

    private static final long AUTHORIZATION_TIMEOUT_MILLIS = 10 * 60 * 1000;
    private static final SecureRandom secureRandom = new SecureRandom();
    private static final Log logger = LogFactory.getLog(SolarEdgeOAuthService.class);

    private final HttpClientApi httpClient;
    private final SolarEdgeScheduler scheduler;

    @Value("${project.solaredge.client-id}")
    private String clientId;

    @Value("${project.solaredge.client-secret}")
    private String clientSecret;

    @Value("${project.solaredge.oauth.redirect-uri}")
    private String redirectUri;

    @Value("${project.solaredge.oauth.setup-token:#{null}}")
    private String setupToken;

    @Value("${project.solaredge.oauth.scopes:SITE_DATA DEVICE_DATA}")
    private String scopes;

    @Value("${project.solaredge.url.authorization:https://connect.solaredge.com/authorize}")
    private String authorizationUrl;

    @Value("${project.solaredge.url.root}")
    private String urlRoot;

    @Value("${project.solaredge.url.token:#{null}}")
    private String tokenUrl;

    private PendingAuthorization pendingAuthorization;

    public SolarEdgeOAuthService(HttpClientApi httpClient, SolarEdgeScheduler scheduler) {
        this.httpClient = httpClient;
        this.scheduler = scheduler;
    }

    public synchronized URI createAuthorizationUri(String suppliedSetupToken) {
        if (StringUtils.isBlank(suppliedSetupToken)
                || StringUtils.isBlank(setupToken)
                || !MessageDigest.isEqual(setupToken.getBytes(StandardCharsets.UTF_8),
                suppliedSetupToken.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException("Invalid SolarEdge OAuth setup token");
        }

        return buildAuthorizationUri();
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void initializeAuthorizationOnStartup() {
        if (scheduler.hasRefreshToken()) {
            return;
        }

        URI authorizationUri = buildAuthorizationUri();
        logger.warn("SolarEdge authorization is required. Open this URL and approve access to complete setup: " + authorizationUri);
    }

    private URI buildAuthorizationUri() {
        byte[] randomState = new byte[32];
        secureRandom.nextBytes(randomState);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(randomState);
        pendingAuthorization = new PendingAuthorization(state, System.currentTimeMillis() + AUTHORIZATION_TIMEOUT_MILLIS);

        return UriComponentsBuilder.fromUriString(authorizationUrl)
                .queryParam("client_id", clientId)
                .queryParam("scope", scopes)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("state", state)
                .build()
                .encode()
                .toUri();
    }

    public synchronized void completeAuthorization(String code, String state) throws Exception {
        if (pendingAuthorization == null || System.currentTimeMillis() > pendingAuthorization.expiresAtMillis()) {
            pendingAuthorization = null;
            throw new IllegalArgumentException("SolarEdge authorization is missing or has expired; start it again");
        }
        if (StringUtils.isBlank(code)) {
            throw new IllegalArgumentException("SolarEdge callback did not include an authorization code");
        }
        if (StringUtils.isNotBlank(state)
                && !MessageDigest.isEqual(pendingAuthorization.state().getBytes(StandardCharsets.UTF_8),
                state.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("SolarEdge callback state did not match the pending authorization");
        }

        pendingAuthorization = null;
        JSONObject requestBody = new JSONObject()
                .put("grant_type", "authorization_code")
                .put("code", code)
                .put("client_id", clientId)
                .put("client_secret", clientSecret)
                .put("redirect_uri", redirectUri);

        String endpoint = StringUtils.isNotBlank(tokenUrl) ? tokenUrl : StringUtils.removeEnd(urlRoot, "/") + "/oauth2/token";
        HttpResponse<String> response = httpClient.post(
                endpoint,
                requestBody.toString(),
                "Content-Type", "application/json",
                "Accept", "application/json"
        );

        if (!HttpStatus.resolve(response.statusCode()).is2xxSuccessful()) {
            throw new IllegalStateException(String.format("SolarEdge authorization-code exchange failed [HTTP %s]",
                    response.statusCode()));
        }

        JSONObject tokenResponse = new JSONObject(response.body());
        String accessToken = tokenResponse.optString("access_token", null);
        String refreshToken = tokenResponse.optString("refresh_token", null);
        if (StringUtils.isAnyBlank(accessToken, refreshToken)) {
            throw new IllegalStateException("SolarEdge token response did not contain both access and refresh tokens");
        }
        scheduler.installOAuthTokens(accessToken, refreshToken, tokenResponse.optLong("expires_in", 3600));
    }

    public synchronized void cancelAuthorization() {
        pendingAuthorization = null;
    }

    private record PendingAuthorization(String state, long expiresAtMillis) {
    }
}