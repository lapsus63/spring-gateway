package com.infovergne.restgw.solaredge;

import com.infovergne.restgw.api.HttpClientApi;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import javax.net.ssl.SSLSession;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class SolarEdgeSchedulerTest {

    private TestHttpClientApi httpClient;
    private SolarEdgeScheduler scheduler;

    static class TestHttpResponse implements HttpResponse<String> {
        private final int statusCode;
        private final String body;

        TestHttpResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }

        @Override
        public int statusCode() {
            return statusCode;
        }

        @Override
        public String body() {
            return body;
        }

        @Override
        public HttpRequest request() {
            return null;
        }

        @Override
        public Optional<HttpResponse<String>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            return HttpHeaders.of(Map.of(), (k, v) -> true);
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return null;
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_2;
        }
    }

    static class TestHttpClientApi extends HttpClientApi {
        HttpResponse<String> responseToReturn;
        HttpResponse<String> postResponseToReturn;
        final List<String> requestedUrls = new ArrayList<>();
        final List<String[]> requestedHeaders = new ArrayList<>();
        final List<String> postedBodies = new ArrayList<>();

        @Override
        public HttpResponse<String> get(String serviceUrl, String... headers) throws Exception {
            requestedUrls.add(serviceUrl);
            requestedHeaders.add(headers);
            if (responseToReturn != null) {
                return responseToReturn;
            }
            return new TestHttpResponse(200, "{}");
        }

        @Override
        public HttpResponse<String> post(String serviceUrl, String body, String... headers) throws Exception {
            requestedUrls.add(serviceUrl);
            postedBodies.add(body);
            requestedHeaders.add(headers);
            if (postResponseToReturn != null) {
                return postResponseToReturn;
            }
            return new TestHttpResponse(200, "{\"access_token\":\"mocked_oauth_access_token\",\"expires_in\":3600}");
        }
    }

    @BeforeEach
    public void setUp() {
        httpClient = new TestHttpClientApi();
        scheduler = new SolarEdgeScheduler(httpClient);
        ReflectionTestUtils.setField(scheduler, "siteId", "123456");
        ReflectionTestUtils.setField(scheduler, "token", "TEST_API_KEY");
        ReflectionTestUtils.setField(scheduler, "urlRoot", "https://monitoringapi.solaredge.com/v2");
        ReflectionTestUtils.setField(scheduler, "urlPower", "/sites/%SITE_ID%/power");
        ReflectionTestUtils.setField(scheduler, "currentPowerFlowTriggerOffMode", "always");
        ReflectionTestUtils.setField(scheduler, "currentPowerFlowTriggerOffThreshold", new BigDecimal("0.20"));
        ReflectionTestUtils.setField(scheduler, "currentPowerFlowTriggerOffUrl", "http://test.local/trigger/off");
        ReflectionTestUtils.setField(scheduler, "currentPowerFlowTriggerOnMode", "on_change");
        ReflectionTestUtils.setField(scheduler, "currentPowerFlowTriggerOnThreshold", new BigDecimal("1.40"));
        ReflectionTestUtils.setField(scheduler, "currentPowerFlowTriggerOnUrl", "http://test.local/trigger/on");
        SolarEdgeScheduler.SOLAR_EDGE_ACTIVE = true;
    }

    @AfterEach
    public void tearDown() {
        SolarEdgeScheduler.SOLAR_EDGE_ACTIVE = false;
    }

    @Test
    public void testBuildServiceUrl_PluralSitesV2() {
        String serviceUrl = scheduler.buildServiceUrl();
        assertEquals("https://monitoringapi.solaredge.com/v2/sites/123456/power", serviceUrl);
    }

    @Test
    public void testBuildServiceUrl_NormalizesLegacySingularSiteToPluralSites() {
        ReflectionTestUtils.setField(scheduler, "urlPower", "/site/%SITE_ID%/currentPowerFlow");
        String serviceUrl = scheduler.buildServiceUrl();
        assertEquals("https://monitoringapi.solaredge.com/v2/sites/123456/power", serviceUrl);
    }

    @Test
    public void testBuildHeaders_DefaultApiKey() throws Exception {
        String[] headers = scheduler.buildHeaders();
        assertArrayEquals(new String[]{"Accept", "application/json", "X-API-Key", "TEST_API_KEY"}, headers);
    }

    @Test
    public void testBuildHeaders_BearerTokenAutoDetect() throws Exception {
        ReflectionTestUtils.setField(scheduler, "token", "Bearer my-oauth-token");
        String[] headers = scheduler.buildHeaders();
        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer my-oauth-token"}, headers);
    }

    @Test
    public void testBuildHeaders_JwtAutoDetect() throws Exception {
        ReflectionTestUtils.setField(scheduler, "token", "eyJhbGciOi...");
        String[] headers = scheduler.buildHeaders();
        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer eyJhbGciOi..."}, headers);
    }

    @Test
    public void testBuildHeaders_ExplicitBearerAuthType() throws Exception {
        ReflectionTestUtils.setField(scheduler, "authType", "bearer");
        ReflectionTestUtils.setField(scheduler, "token", "raw-token-123");
        String[] headers = scheduler.buildHeaders();
        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer raw-token-123"}, headers);
    }

    @Test
    public void testBuildHeaders_ExplicitAuthHeader() throws Exception {
        ReflectionTestUtils.setField(scheduler, "authHeader", "Authorization");
        ReflectionTestUtils.setField(scheduler, "token", "oauth-access-token");
        String[] headers = scheduler.buildHeaders();
        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer oauth-access-token"}, headers);
    }

    @Test
    public void testBuildHeaders_WithAccountKey() throws Exception {
        ReflectionTestUtils.setField(scheduler, "accountKey", "MY_ACCOUNT_KEY");
        String[] headers = scheduler.buildHeaders();
        assertArrayEquals(new String[]{"Accept", "application/json", "X-API-Key", "TEST_API_KEY", "X-Account-Key", "MY_ACCOUNT_KEY"}, headers);
    }

    @Test
    public void testBuildHeaders_OAuth2WithoutRefreshTokenFails() {
        ReflectionTestUtils.setField(scheduler, "clientId", "my-client-id");
        ReflectionTestUtils.setField(scheduler, "clientSecret", "my-client-secret");
        ReflectionTestUtils.setField(scheduler, "token", null);

        IllegalStateException exception = assertThrows(IllegalStateException.class, scheduler::buildHeaders);

        assertTrue(exception.getMessage().contains("refresh token"));
        assertTrue(httpClient.postedBodies.isEmpty());
    }

    @Test
    public void testBuildHeaders_OAuth2RefreshTokenFlow() throws Exception {
        ReflectionTestUtils.setField(scheduler, "clientId", "my-client-id");
        ReflectionTestUtils.setField(scheduler, "clientSecret", "my-client-secret");
        ReflectionTestUtils.setField(scheduler, "refreshToken", "initial-refresh-token");
        ReflectionTestUtils.setField(scheduler, "token", null);

        httpClient.postResponseToReturn = new TestHttpResponse(200, """
                {
                  "access_token": "token-from-refresh",
                  "expires_in": 7200,
                  "refresh_token": "new-rotated-refresh-token"
                }
                """);

        String[] headers = scheduler.buildHeaders();

        assertArrayEquals(new String[]{"Accept", "application/json", "Authorization", "Bearer token-from-refresh"}, headers);
        assertEquals(1, httpClient.postedBodies.size());
        JSONObject requestBody = new JSONObject(httpClient.postedBodies.get(0));
        assertEquals("refresh_token", requestBody.getString("grant_type"));
        assertEquals("my-client-id", requestBody.getString("client_id"));
        assertEquals("my-client-secret", requestBody.getString("client_secret"));
        assertEquals("initial-refresh-token", requestBody.getString("refresh_token"));
        assertArrayEquals(new String[]{"Content-Type", "application/json", "Accept", "application/json"},
                httpClient.requestedHeaders.get(0));
        assertEquals("new-rotated-refresh-token", ReflectionTestUtils.getField(scheduler, "refreshToken"));
    }

    @Test
    public void testLoadCurrentPowerFlow_UsesLatestNonNullPowerValueAndTriggersOn() throws Exception {
        httpClient.responseToReturn = new TestHttpResponse(200, """
                {
                  "resolution": "QUARTER_HOUR",
                  "unit": "W",
                  "values": [
                    { "date": "2026-11-30T15:00:00Z", "value": 500 },
                    { "date": "2026-11-30T15:15:00Z", "value": null },
                    { "date": "2026-11-30T15:30:00Z", "value": 1800 }
                  ]
                }
                """);

        scheduler.loadCurrentPowerFlow();

        assertEquals(2, httpClient.requestedUrls.size());
        assertTrue(httpClient.requestedUrls.get(0).startsWith("https://monitoringapi.solaredge.com/v2/sites/123456/power?"));
        assertTrue(httpClient.requestedUrls.get(0).contains("resolution=QUARTER_HOUR"));
        assertTrue(httpClient.requestedUrls.get(0).contains("unit=W"));
        assertTrue(httpClient.requestedUrls.get(0).contains("from="));
        assertTrue(httpClient.requestedUrls.get(0).contains("to="));
        assertEquals("http://test.local/trigger/on", httpClient.requestedUrls.get(1));
    }

    @Test
    public void testLoadCurrentPowerFlow_UsesLatestPowerValueAndTriggersOff() throws Exception {
        httpClient.responseToReturn = new TestHttpResponse(200, """
                {
                  "unit": "W",
                  "values": [
                    { "date": "2026-11-30T15:00:00Z", "value": 2500 },
                    { "date": "2026-11-30T15:15:00Z", "value": 100 }
                  ]
                }
                """);

        scheduler.loadCurrentPowerFlow();

        assertEquals(2, httpClient.requestedUrls.size());
        assertEquals("http://test.local/trigger/off", httpClient.requestedUrls.get(1));
    }

    @Test
    public void testLoadCurrentPowerFlow_EmptyPowerValuesTriggersOffForSecurity() throws Exception {
        httpClient.responseToReturn = new TestHttpResponse(200, """
                { "unit": "W", "values": [] }
                """);

        scheduler.loadCurrentPowerFlow();

        assertEquals(2, httpClient.requestedUrls.size());
        assertEquals("http://test.local/trigger/off", httpClient.requestedUrls.get(1));
    }

    @Test
    public void testLoadCurrentPowerFlow_HttpError_TriggersOffForSecurity() throws Exception {
        httpClient.responseToReturn = new TestHttpResponse(503, "Scheduled V1 deprecation window or service unavailable");

        scheduler.loadCurrentPowerFlow();

        // 1st request is API call, 2nd request is triggerOff
        assertEquals(2, httpClient.requestedUrls.size());
        assertTrue(httpClient.requestedUrls.get(0).startsWith("https://monitoringapi.solaredge.com/v2/sites/123456/power?"));
        assertEquals("http://test.local/trigger/off", httpClient.requestedUrls.get(1));
    }

    @Test
    public void testLoadCurrentPowerFlow_Inactive_DoesNothing() throws Exception {
        SolarEdgeScheduler.SOLAR_EDGE_ACTIVE = false;

        scheduler.loadCurrentPowerFlow();

        assertTrue(httpClient.requestedUrls.isEmpty());
    }
}
