package com.infovergne.restgw.solaredge.services;

import com.infovergne.restgw.solaredge.SolarEdgeOAuthService;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@RestController
@ConditionalOnExpression("!'${project.solaredge.client-id:}'.isEmpty() && !'${project.solaredge.client-secret:}'.isEmpty() && !'${project.solaredge.oauth.redirect-uri:}'.isEmpty() && !'${project.solaredge.oauth.setup-token:}'.isEmpty()")
public class SolarEdgeOAuthController {

    private static final Log logger = LogFactory.getLog(SolarEdgeOAuthController.class);

    private final SolarEdgeOAuthService oauthService;

    public SolarEdgeOAuthController(SolarEdgeOAuthService oauthService) {
        this.oauthService = oauthService;
    }

    @PostMapping("/solaredge/oauth/authorize")
    public ResponseEntity<Void> authorize(@RequestHeader(value = "X-SolarEdge-Setup-Token", required = false) String setupToken) {
        try {
            URI authorizationUri = oauthService.createAuthorizationUri(setupToken);
            return ResponseEntity.status(HttpStatus.SEE_OTHER).location(authorizationUri).build();
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }

    @GetMapping("/solaredge/oauth/callback")
    public ResponseEntity<String> callback(
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "error", required = false) String error) {
        if (error != null) {
            oauthService.cancelAuthorization();
            return ResponseEntity.badRequest().body("SolarEdge authorization was denied: " + error);
        }
        try {
            oauthService.completeAuthorization(code, state);
            return ResponseEntity.ok("SolarEdge authorization completed; refresh token persisted on the server.");
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        } catch (Exception e) {
            logger.error("SolarEdge OAuth callback failed: " + e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body("SolarEdge token exchange failed; check the application logs.");
        }
    }
}