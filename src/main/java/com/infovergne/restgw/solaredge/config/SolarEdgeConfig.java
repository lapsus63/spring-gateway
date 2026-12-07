package com.infovergne.restgw.solaredge.config;


import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnExpression("!'${project.solaredge.token:}'.isEmpty() || !'${project.solaredge.client-id:}'.isEmpty()")
public class SolarEdgeConfig {

    @Value("${project.solaredge.token:#{null}}")
    private String token;

    @Value("${project.solaredge.client-id:#{null}}")
    private String clientId;

    @Value("${project.solaredge.client-secret:#{null}}")
    private String clientSecret;

    public String getToken() {
        if (StringUtils.isNotBlank(token)) {
            return token;
        }
        return clientSecret;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }
}
