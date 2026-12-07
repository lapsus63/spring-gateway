package com.infovergne.restgw.solaredge;

import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SolarEdgeOAuthServiceTest {

    @TempDir
    Path tempDir;

    private SolarEdgeSchedulerTest.TestHttpClientApi httpClient;
    private SolarEdgeScheduler scheduler;
    private SolarEdgeOAuthService oauthService;
    private Path refreshTokenFile;

    @BeforeEach
    void setUp() {
        httpClient = new SolarEdgeSchedulerTest.TestHttpClientApi();
        scheduler = new SolarEdgeScheduler(httpClient);
        refreshTokenFile = tempDir.resolve("refresh-token");
        ReflectionTestUtils.setField(scheduler, "clientId", "client-id");
        ReflectionTestUtils.setField(scheduler, "clientSecret", "client-secret");
        ReflectionTestUtils.setField(scheduler, "urlRoot", "https://monitoringapi.solaredge.com/v2");
        ReflectionTestUtils.setField(scheduler, "refreshTokenFile", refreshTokenFile.toString());

        oauthService = new SolarEdgeOAuthService(httpClient, scheduler);
        ReflectionTestUtils.setField(oauthService, "clientId", "client-id");
        ReflectionTestUtils.setField(oauthService, "clientSecret", "client-secret");
        ReflectionTestUtils.setField(oauthService, "redirectUri", "https://gateway.example/solaredge/oauth/callback");
        ReflectionTestUtils.setField(oauthService, "setupToken", "setup-secret");
        ReflectionTestUtils.setField(oauthService, "scopes", "SITE_DATA DEVICE_DATA");
        ReflectionTestUtils.setField(oauthService, "authorizationUrl", "https://connect.solaredge.com/authorize");
        ReflectionTestUtils.setField(oauthService, "urlRoot", "https://monitoringapi.solaredge.com/v2");
    }

    @Test
    void createAuthorizationUriIncludesSolarEdgeParametersAndRandomState() {
        URI firstUri = oauthService.createAuthorizationUri("setup-secret");
        URI secondUri = oauthService.createAuthorizationUri("setup-secret");

        var firstParams = UriComponentsBuilder.fromUri(firstUri).build().getQueryParams();
        var secondParams = UriComponentsBuilder.fromUri(secondUri).build().getQueryParams();

        assertEquals("https://connect.solaredge.com/authorize", firstUri.getScheme() + "://" + firstUri.getRawAuthority() + firstUri.getRawPath());
        assertEquals("client-id", firstParams.getFirst("client_id"));
        assertEquals("SITE_DATA%20DEVICE_DATA", firstParams.getFirst("scope"));
        assertEquals("https://gateway.example/solaredge/oauth/callback", firstParams.getFirst("redirect_uri"));
        assertNotNull(firstParams.getFirst("state"));
        assertNotEquals(firstParams.getFirst("state"), secondParams.getFirst("state"));
    }

    @Test
    void createAuthorizationUriRequiresSetupToken() {
        assertThrows(SecurityException.class, () -> oauthService.createAuthorizationUri("wrong-secret"));
        assertThrows(SecurityException.class, () -> oauthService.createAuthorizationUri(null));
    }

    @Test
    void initializeAuthorizationOnStartupCreatesAuthorizationWhenNoRefreshTokenExists() {
        ReflectionTestUtils.setField(oauthService, "setupToken", null);

        oauthService.initializeAuthorizationOnStartup();

        assertNotNull(ReflectionTestUtils.getField(oauthService, "pendingAuthorization"));
    }

    @Test
    void initializeAuthorizationOnStartupDoesNothingWhenRefreshTokenExists() throws Exception {
        scheduler.installOAuthTokens("access-token", "refresh-token", 3600);

        oauthService.initializeAuthorizationOnStartup();

        assertNull(ReflectionTestUtils.getField(oauthService, "pendingAuthorization"));
    }

    @Test
    void completeAuthorizationExchangesCodeAndPersistsRefreshTokenWhenStateIsOmitted() throws Exception {
        oauthService.createAuthorizationUri("setup-secret");
        httpClient.postResponseToReturn = new SolarEdgeSchedulerTest.TestHttpResponse(200, """
                {
                  "access_token": "access-token",
                  "refresh_token": "refresh-token",
                  "expires_in": 7200
                }
                """);

        oauthService.completeAuthorization("single-use-code", null);

        assertEquals("https://monitoringapi.solaredge.com/v2/oauth2/token", httpClient.requestedUrls.get(0));
        JSONObject requestBody = new JSONObject(httpClient.postedBodies.get(0));
        assertEquals("authorization_code", requestBody.getString("grant_type"));
        assertEquals("single-use-code", requestBody.getString("code"));
        assertEquals("client-id", requestBody.getString("client_id"));
        assertEquals("client-secret", requestBody.getString("client_secret"));
        assertEquals("https://gateway.example/solaredge/oauth/callback", requestBody.getString("redirect_uri"));
        assertArrayEquals(new String[]{"Content-Type", "application/json", "Accept", "application/json"},
                httpClient.requestedHeaders.get(0));
        assertEquals("refresh-token", Files.readString(refreshTokenFile, StandardCharsets.UTF_8));
        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer access-token"},
                scheduler.buildHeaders());
    }

    @Test
    void completeAuthorizationRejectsMismatchedStateWithoutExchangingCode() throws Exception {
        URI authorizationUri = oauthService.createAuthorizationUri("setup-secret");
        String state = UriComponentsBuilder.fromUri(authorizationUri).build().getQueryParams().getFirst("state");

        assertThrows(IllegalArgumentException.class, () -> oauthService.completeAuthorization("code", "wrong-state"));
        assertTrue(httpClient.postedBodies.isEmpty());

        httpClient.postResponseToReturn = new SolarEdgeSchedulerTest.TestHttpResponse(200,
                "{\"access_token\":\"access\",\"refresh_token\":\"refresh\"}");
        oauthService.completeAuthorization("code", state);
        assertEquals(1, httpClient.postedBodies.size());
    }

    @Test
    void refreshTokenRotationIsPersistedAndLoadedAfterRestart() throws Exception {
        scheduler.installOAuthTokens("expired-access-token", "old-refresh-token", 0);
        httpClient.postResponseToReturn = new SolarEdgeSchedulerTest.TestHttpResponse(200,
                "{\"access_token\":\"new-access-token\",\"refresh_token\":\"rotated-refresh-token\",\"expires_in\":3600}");

        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer new-access-token"},
                scheduler.buildHeaders());
        assertEquals("rotated-refresh-token", Files.readString(refreshTokenFile, StandardCharsets.UTF_8));

        SolarEdgeScheduler restartedScheduler = new SolarEdgeScheduler(httpClient);
        ReflectionTestUtils.setField(restartedScheduler, "refreshTokenFile", refreshTokenFile.toString());
        restartedScheduler.loadPersistedRefreshToken();
        assertEquals("rotated-refresh-token", ReflectionTestUtils.getField(restartedScheduler, "refreshToken"));
    }

    @Test
    void persistedRefreshTokenHasOwnerOnlyPermissions() throws Exception {
        scheduler.installOAuthTokens("access-token", "refresh-token", 3600);

        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(refreshTokenFile);

        assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), permissions);
    }
}