# spring-gateway
A simple GET gateway accessible from outside to control LAN things or VirtualSmartHome switches.

# Architecture

![rest-gw-flows.drawio.png](doc%2Frest-gw-flows.drawio.png)

# Connection with Kodi

- See locally JSON RPC specifications from `http://your.kodi.url:8080/jsonrpc`
- See also https://kodi.wiki/view/JSON-RPC_API/v12

# Connection with Alexa

Add skill `URL Switch` to your Alexa account, then configure your 'switches' from the [plugin website](https://www.virtualsmarthome.xyz/url_switch).
The switches will be recognized automatically by Alexa, you just have to tell `switch on`, `switch off` or `trigger routine` your switch-name.

# SolarEdge Site Access (OAuth)

Configure `project.solaredge.client-id` and `client-secret`, then register the exact public callback URL `https://your-host/solaredge/oauth/callback` in the SolarEdge developer application. Set `project.solaredge.oauth.redirect-uri` to that same URL. A separate, strong `project.solaredge.oauth.setup-token` is only needed if you want to restart authorization through the manual endpoint below.

When the application starts without a refresh token, it automatically creates and logs the SolarEdge authorization URL. Open that URL in a browser and approve access; SolarEdge then calls the configured callback, and the application exchanges the code and stores the refresh token. This consent step must be completed once by a user; SolarEdge does not allow the application to approve access silently.

If you need to restart authorization manually, use the protected endpoint and open the returned `Location` URL in a browser:

```bash
curl -i -X POST \
  -H "X-SolarEdge-Setup-Token: <your-setup-token>" \
  https://your-host/solaredge/oauth/authorize
```

The refresh token is stored in `project.solaredge.oauth.refresh-token-file` (default: `./.solaredge-refresh-token`), with owner-only permissions where supported. The same file is updated whenever SolarEdge rotates the refresh token, so keep it on persistent storage and do not commit it. The default scopes are `SITE_DATA DEVICE_DATA`.

# SolarEdge power readings

The scheduler reads the latest non-null measurement from the v2 `GET /sites/{siteId}/power` series using `QUARTER_HOUR` resolution, `W` units, and a rolling six-hour time range. It converts the measurement to kW before applying `triggerOffThreshold` and `triggerOnThreshold`. This endpoint reports site production, not household consumption or grid export, so the thresholds now apply to production rather than surplus power; its readings are quarter-hour averages, not instantaneous power. The old `url.currentPowerFlow` setting is still accepted and automatically redirected to `/power`; new configurations should use `url.power`.

# How to build

### Prerequisites

- Java 17 installed
- Maven installed

### Build steps

```bash
export JAVA_HOME=$(locate java | grep -e 'jdk.*17.*bin/java$'  | sed 's#/bin/java##')
mvn clean install
# mvn spring-boot:build-image
```