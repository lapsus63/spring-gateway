package com.infovergne.restgw.solaredge;

import com.infovergne.restgw.api.HttpClientApi;
import jakarta.annotation.PostConstruct;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnExpression("!'${project.solaredge.token:}'.isEmpty() || !'${project.solaredge.client-id:}'.isEmpty()")
public class SolarEdgeScheduler {

    public static final String TEMPLATE_SITE_ID = "%SITE_ID%";

    public static final String TRIGGER_MODE_ALWAYS = "always";

    public static final String TRIGGER_MODE_ON_CHANGE = "on_change";

    private static final Log logger = LogFactory.getLog(SolarEdgeScheduler.class);

    public static boolean SOLAR_EDGE_ACTIVE = false;

    private final HttpClientApi httpClient;

    @Value("${project.solaredge.site_id}")
    private String siteId;

    @Value("${project.solaredge.token:#{null}}")
    private String token;

    @Value("${project.solaredge.client-id:#{null}}")
    private String clientId;

    @Value("${project.solaredge.client-secret:#{null}}")
    private String clientSecret;

    @Value("${project.solaredge.refresh-token:#{null}}")
    private String refreshToken;

    @Value("${project.solaredge.oauth.refresh-token-file:./.solaredge-refresh-token}")
    private String refreshTokenFile;

    @Value("${project.solaredge.account-key:#{null}}")
    private String accountKey;

    @Value("${project.solaredge.auth-type:#{null}}")
    private String authType;

    @Value("${project.solaredge.auth-header:#{null}}")
    private String authHeader;

    @Value("${project.solaredge.url.root}")
    private String urlRoot;

    @Value("${project.solaredge.url.token:#{null}}")
    private String urlToken;

    @Value("${project.solaredge.url.power:${project.solaredge.url.currentPowerFlow:/sites/%SITE_ID%/power}}")
    private String urlPower;

    @Value("${project.solaredge.currentPowerFlow.triggerOffMode}")
    private String currentPowerFlowTriggerOffMode;

    @Value("${project.solaredge.currentPowerFlow.triggerOffThreshold}")
    private BigDecimal currentPowerFlowTriggerOffThreshold;

    @Value("${project.solaredge.currentPowerFlow.triggerOffUrl}")
    private String currentPowerFlowTriggerOffUrl;

    @Value("${project.solaredge.currentPowerFlow.triggerOnMode}")
    private String currentPowerFlowTriggerOnMode;

    @Value("${project.solaredge.currentPowerFlow.triggerOnThreshold}")
    private BigDecimal currentPowerFlowTriggerOnThreshold;

    @Value("${project.solaredge.currentPowerFlow.triggerOnUrl}")
    private String currentPowerFlowTriggerOnUrl;

    private int currentPowerFlowActivation = 0;

    private String cachedAccessToken;
    private long tokenExpirationTimeMillis = 0;

    public SolarEdgeScheduler(HttpClientApi httpClient) {
        this.httpClient = httpClient;
    }

    @PostConstruct
    void loadPersistedRefreshToken() {
        if (StringUtils.isBlank(refreshTokenFile)) {
            return;
        }
        Path path = Path.of(refreshTokenFile);
        if (Files.isRegularFile(path)) {
            try {
                String persistedToken = Files.readString(path, StandardCharsets.UTF_8).trim();
                if (StringUtils.isNotBlank(persistedToken)) {
                    refreshToken = persistedToken;
                }
            } catch (IOException e) {
                throw new IllegalStateException("Unable to read the persisted SolarEdge refresh token", e);
            }
        }
    }

    public synchronized void installOAuthTokens(String accessToken, String newRefreshToken, long expiresInSeconds) throws IOException {
        if (StringUtils.isAnyBlank(accessToken, newRefreshToken)) {
            throw new IllegalArgumentException("SolarEdge OAuth response must include access and refresh tokens");
        }
        refreshToken = newRefreshToken;
        persistRefreshToken(newRefreshToken);
        cachedAccessToken = accessToken;
        tokenExpirationTimeMillis = System.currentTimeMillis() + (expiresInSeconds * 1000);
    }

    public synchronized boolean hasRefreshToken() {
        return StringUtils.isNotBlank(refreshToken);
    }

    String buildServiceUrl() {
        String path = urlPower;
        // SolarEdge API v2 standardizes resource collection to plural /sites/
        if (path.contains("/site/") && !path.contains("/sites/")) {
            logger.warn("Endpoint path contains legacy '/site/' pattern. Automatically converting to '/sites/' for API v2 compliance.");
            path = path.replace("/site/", "/sites/");
        }
        if (path.endsWith("/currentPowerFlow")) {
            logger.warn("SolarEdge API v2 currentPowerFlow is unavailable; using the supported /power endpoint instead.");
            path = path.substring(0, path.length() - "currentPowerFlow".length()) + "power";
        }
        String urlTemplate = String.format("%s%s", urlRoot, path);
        return urlTemplate.replace(TEMPLATE_SITE_ID, siteId);
    }

    String buildPowerUrl() {
        Instant to = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant from = to.minus(6, ChronoUnit.HOURS);
        return UriComponentsBuilder.fromUriString(buildServiceUrl())
                .queryParam("resolution", "QUARTER_HOUR")
                .queryParam("unit", "W")
                .queryParam("from", from)
                .queryParam("to", to)
                .encode()
                .build()
                .toUriString();
    }

    protected synchronized String getValidToken() throws Exception {
        if (StringUtils.isBlank(clientId) || StringUtils.isBlank(clientSecret)) {
            return token;
        }

        long now = System.currentTimeMillis();
        if (cachedAccessToken != null && now < (tokenExpirationTimeMillis - 60_000)) {
            return cachedAccessToken;
        }

        refreshOAuthToken();
        return cachedAccessToken;
    }

    private void refreshOAuthToken() throws Exception {
        String tokenEndpoint = StringUtils.isNotBlank(urlToken) ? urlToken : urlRoot + "/oauth2/token";
        if (StringUtils.isBlank(refreshToken)) {
            throw new IllegalStateException("SolarEdge OAuth2 requires a refresh token. Complete the authorization-code flow first.");
        }

        JSONObject requestBody = new JSONObject()
                .put("grant_type", "refresh_token")
                .put("client_id", clientId)
                .put("client_secret", clientSecret)
                .put("refresh_token", refreshToken);

        HttpResponse<String> response = httpClient.post(
                tokenEndpoint,
                requestBody.toString(),
                "Content-Type", "application/json",
                "Accept", "application/json"
        );

        if (HttpStatus.resolve(response.statusCode()).is2xxSuccessful()) {
            JSONObject json = new JSONObject(response.body());
            String nextRefreshToken = json.optString("refresh_token", refreshToken);
            refreshToken = nextRefreshToken;
            persistRefreshToken(nextRefreshToken);
            cachedAccessToken = json.getString("access_token");
            long expiresInSeconds = json.optLong("expires_in", 3600);
            tokenExpirationTimeMillis = System.currentTimeMillis() + (expiresInSeconds * 1000);
            logger.info("Successfully acquired SolarEdge OAuth2 access token (expires in " + expiresInSeconds + "s)");
        } else {
            throw new IllegalStateException(String.format("Failed to acquire OAuth2 token [HTTP %s]: %s",
                    response.statusCode(), response.body()));
        }
    }

    private void persistRefreshToken(String tokenToPersist) throws IOException {
        if (StringUtils.isBlank(refreshTokenFile) || StringUtils.isBlank(tokenToPersist)) {
            return;
        }

        Path path = Path.of(refreshTokenFile).toAbsolutePath();
        Path parent = path.getParent();
        Files.createDirectories(parent);
        Path temporaryFile = Files.createTempFile(parent, ".solaredge-refresh-token-", ".tmp");
        try {
            setOwnerOnlyPermissions(temporaryFile);
            Files.writeString(temporaryFile, tokenToPersist, StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(temporaryFile, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, path, StandardCopyOption.REPLACE_EXISTING);
            }
            setOwnerOnlyPermissions(path);
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    private void setOwnerOnlyPermissions(Path path) throws IOException {
        try {
            Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(path, ownerOnly);
        } catch (UnsupportedOperationException ignored) {
            // The token file remains usable on filesystems without POSIX permissions.
        }
    }

    String[] buildHeaders() throws Exception {
        List<String> headers = new ArrayList<>();
        headers.add("Accept");
        headers.add("application/json");

        String effectiveToken = getValidToken();

        boolean isOAuth = StringUtils.isNotBlank(clientId)
                || "bearer".equalsIgnoreCase(authType)
                || "oauth".equalsIgnoreCase(authType)
                || "Authorization".equalsIgnoreCase(authHeader)
                || StringUtils.startsWithIgnoreCase(effectiveToken, "Bearer ")
                || (effectiveToken != null && effectiveToken.startsWith("ey"));

        if (StringUtils.isNotBlank(authHeader) && !"Authorization".equalsIgnoreCase(authHeader)) {
            headers.add(authHeader);
            headers.add(effectiveToken);
        } else if ("api-key".equalsIgnoreCase(authType)) {
            headers.add("X-API-Key");
            headers.add(effectiveToken);
        } else if (isOAuth) {
            String authValue = StringUtils.startsWithIgnoreCase(effectiveToken, "Bearer ") ? effectiveToken : "Bearer " + effectiveToken;
            headers.add("Authorization");
            headers.add(authValue);
        } else {
            headers.add("X-API-Key");
            headers.add(effectiveToken);
        }

        if (StringUtils.isNotBlank(accountKey)) {
            headers.add("X-Account-Key");
            headers.add(accountKey);
        }

        return headers.toArray(new String[0]);
    }

    @Scheduled(fixedDelay = 20, timeUnit = TimeUnit.SECONDS)
    public void loadCurrentPowerFlow() throws Exception {

        if (!SOLAR_EDGE_ACTIVE) {
            return;
        }
        try {
            String serviceUrl = buildPowerUrl();
            String[] headers = buildHeaders();
            HttpResponse<String> response = httpClient.get(serviceUrl, headers);
            if (HttpStatus.resolve(response.statusCode()).is2xxSuccessful()) {
                JSONObject jsonBody = new JSONObject(response.body());
                updateCurrentMetrics(latestPowerValue(jsonBody), jsonBody.optString("unit"));
            } else {
                throw new IllegalStateException(String.format("Unsuccessful SolarEdge API v2 response [HTTP %s]: %s",
                        response.statusCode(), response.body()));
            }
        } catch (Exception e) {
            logger.error("Error loading SolarEdge site power: " + e.getMessage(), e);
            logger.info("Triggering OFF for security purposes");
            triggerOff();
        }
    }

    private BigDecimal latestPowerValue(JSONObject jsonObject) {
        JSONArray values = jsonObject.optJSONArray("values");
        if (values == null || values.isEmpty()) {
            throw new IllegalStateException("SolarEdge power response contains no values");
        }

        for (int i = values.length() - 1; i >= 0; i--) {
            JSONObject measurement = values.optJSONObject(i);
            if (measurement == null) {
                continue;
            }
            Object value = measurement.opt("value");
            if (value == null || JSONObject.NULL.equals(value)) {
                continue;
            }
            if (value instanceof Number) {
                return new BigDecimal(value.toString());
            }
            throw new IllegalStateException("SolarEdge power response contains a non-numeric value");
        }

        throw new IllegalStateException("SolarEdge power response contains no non-null power values");
    }

    void updateCurrentMetrics(BigDecimal productionPower, String unit) throws Exception {
        if ("W".equalsIgnoreCase(unit)) {
            productionPower = productionPower.divide(BigDecimal.valueOf(1000), 4, RoundingMode.HALF_UP);
        } else if (!"kW".equalsIgnoreCase(unit)) {
            throw new IllegalStateException("Unsupported SolarEdge power unit: " + unit);
        }

        logger.info(String.format("SolarEdge site production is %s kW", productionPower.setScale(2, RoundingMode.HALF_UP).toPlainString()));

        boolean triggerOff = productionPower.compareTo(currentPowerFlowTriggerOffThreshold) < 0;
        triggerOff &= TRIGGER_MODE_ALWAYS.equals(currentPowerFlowTriggerOffMode) || currentPowerFlowActivation >= 0;

        boolean triggerOn = productionPower.compareTo(currentPowerFlowTriggerOnThreshold) > 0;
        triggerOn &= TRIGGER_MODE_ALWAYS.equals(currentPowerFlowTriggerOnMode) || currentPowerFlowActivation <= 0;

        if (triggerOff) {
            triggerOff();
        } else if (triggerOn) {
            triggerOn();
        }
    }

    private void triggerOn() throws Exception {
        logger.info("SolarEdge site production is high ; triggering the switch on");
        httpClient.get(currentPowerFlowTriggerOnUrl);
        currentPowerFlowActivation = 1;
    }

    private void triggerOff() throws Exception {
        logger.info("SolarEdge site production is too low ; triggering the switch off");
        httpClient.get(currentPowerFlowTriggerOffUrl);
        currentPowerFlowActivation = -1;
    }
}
