package dev.mozhno.integrations;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.mozhno.events.DomainEvent;
import dev.mozhno.spi.WebhookLimitSpi;

@Service
public class CustomWebhookService {

    private static final Logger log = LoggerFactory.getLogger(CustomWebhookService.class);
    private static final ObjectMapper objectMapper = new ObjectMapper();

    private final HttpClient httpClient;
    private final TemplateRenderer renderer;
    private final IntegrationRepository repository;
    private final WebhookLimitSpi webhookLimitSpi;
    private final WebhookProperties webhookProperties;

    public CustomWebhookService(HttpClient httpClient, TemplateRenderer renderer,
                                IntegrationRepository repository,
                                WebhookLimitSpi webhookLimitSpi,
                                WebhookProperties webhookProperties) {
        this.httpClient = httpClient;
        this.renderer = renderer;
        this.repository = repository;
        this.webhookLimitSpi = webhookLimitSpi;
        this.webhookProperties = webhookProperties;
    }

    public void dispatch(Integration integration, DomainEvent event) {
        try {
            Map<String, Object> config = parseConfig(integration.getConfigJson());
            String url = (String) config.get("url");
            if (url == null || url.isBlank()) {
                return;
            }

            URI uri = URI.create(url);
            if (!isValidWebhookUrl(url)) {
                if (!"https".equalsIgnoreCase(uri.getScheme())) {
                    updateStatus(integration, "URL must use HTTPS: " + url);
                } else {
                    updateStatus(integration, "Blocked non-public host: " + uri.getHost());
                }
                return;
            }

            if (!webhookLimitSpi.tryConsume(integration.getProjectId())) {
                updateStatus(integration, "Webhook delivery limit exceeded");
                return;
            }

            Map<String, String> headers = resolveHeaders(config);
            String bodyTemplate = (String) config.getOrDefault("body", "");
            Map<String, String> context = buildContext(event);
            String renderedBody = renderer.render(bodyTemplate, context);

            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofSeconds(webhookProperties.getRequestTimeoutSeconds()))
                .POST(bodyTemplate.isEmpty() && renderedBody.isEmpty()
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(renderedBody));

            for (var entry : headers.entrySet()) {
                requestBuilder.header(entry.getKey(), entry.getValue());
            }

            HttpRequest request = requestBuilder.build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 400) {
                updateStatus(integration, "HTTP " + response.statusCode() + ": " + truncate(response.body()));
            } else {
                clearStatus(integration);
            }

            log.info("Webhook {} dispatched to {}: status={}", integration.getId(), url, response.statusCode());
        } catch (IOException e) {
            log.error("Failed to dispatch webhook {}: {}", integration.getId(), e.getMessage());
            updateStatus(integration, e.getClass().getSimpleName() + ": " + truncate(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Webhook {} dispatch interrupted", integration.getId());
            updateStatus(integration, "Interrupted");
        } catch (RuntimeException e) {
            log.error("Unexpected error dispatching webhook {}: {}", integration.getId(), e.getMessage(), e);
            updateStatus(integration, e.getClass().getSimpleName() + ": " + truncate(e.getMessage()));
        }
    }

    private void updateStatus(Integration integration, String error) {
        integration.setLastError(error);
        repository.save(integration);
    }

    private void clearStatus(Integration integration) {
        if (integration.getLastError() != null) {
            integration.setLastError(null);
            repository.save(integration);
        }
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> resolveHeaders(Map<String, Object> config) {
        Object headersObj = config.get("headers");
        if (headersObj instanceof Map) {
            Map<String, String> result = new HashMap<>();
            ((Map<String, Object>) headersObj).forEach((k, v) -> result.put(k, String.valueOf(v)));
            return result;
        }
        return Map.of("Content-Type", "application/json");
    }

    private Map<String, String> buildContext(DomainEvent event) {
        Map<String, String> ctx = new HashMap<>();
        ctx.put("action", nullToEmpty(event.action()));
        ctx.put("resourceType", nullToEmpty(event.resourceType()));
        ctx.put("resourceId", event.resourceId() != null ? String.valueOf(event.resourceId()) : "");
        ctx.put("resourceName", nullToEmpty(event.resourceName()));
        ctx.put("details", nullToEmpty(event.details()));
        ctx.put("projectId", event.projectId() != null ? String.valueOf(event.projectId()) : "");
        ctx.put("user.id", event.userId() != null ? String.valueOf(event.userId()) : "");
        ctx.put("user.name", nullToEmpty(event.userName()));
        ctx.put("user.email", nullToEmpty(event.userEmail()));
        ctx.put("timestamp", Instant.now().toString());
        return ctx;
    }

    private Map<String, Object> parseConfig(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(configJson, new TypeReference<Map<String, Object>>() {});
        } catch (IOException e) {
            log.warn("Failed to parse integration config JSON: {}", configJson, e);
            return Map.of();
        }
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }

    private static boolean isPublicHost(String host) {
        if (host == null || host.isBlank()) return false;
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) return false;
            // Every resolved address must be public. This blocks hosts with mixed
            // public/private A/AAAA records used to smuggle a private target.
            for (InetAddress addr : addresses) {
                if (!isPublicAddress(addr)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static boolean isPublicAddress(InetAddress addr) {
        if (addr.isLoopbackAddress()
            || addr.isLinkLocalAddress()
            || addr.isSiteLocalAddress()
            || addr.isAnyLocalAddress()
            || addr.isMulticastAddress()) {
            return false;
        }
        byte[] ip = addr.getAddress();
        if (ip.length == 4) {
            int first = ip[0] & 0xFF;
            int second = ip[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 192.0.0.0/24, 198.18.0.0/15, 240.0.0.0/4
            // (reserved, includes limited broadcast 255.255.255.255)
            if (first == 0
                || (first == 100 && second >= 64 && second <= 127)
                || (first == 192 && second == 0 && (ip[2] & 0xFF) == 0)
                || (first == 198 && (second == 18 || second == 19))
                || (first & 0xF0) == 0xF0) {
                return false;
            }
        } else if (ip.length == 16) {
            int first = ip[0] & 0xFF;
            // fc00::/7 (unique local), fec0::/10 (deprecated site local)
            if ((first & 0xFE) == 0xFC) {
                return false;
            }
            // IPv4-mapped IPv6 addresses (::ffff:a.b.c.d) are checked as IPv4.
            if (ip[10] == (byte) 0xff && ip[11] == (byte) 0xff) {
                try {
                    byte[] v4 = new byte[]{ip[12], ip[13], ip[14], ip[15]};
                    return isPublicAddress(InetAddress.getByAddress(v4));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
            // 6to4 (2002::/16)
            if (first == 0x20 && (ip[1] & 0xFF) == 0x02) {
                return false;
            }
            // Teredo (2001:0000::/32)
            if (first == 0x20 && (ip[1] & 0xFF) == 0x01 && ip[2] == 0 && ip[3] == 0) {
                return false;
            }
            // NAT64 well-known prefix (64:ff9b::/96)
            if (ip[0] == 0x00 && (ip[1] & 0xFF) == 0x64 && (ip[2] & 0xFF) == 0xFF && (ip[3] & 0xFF) == 0x9B) {
                return false;
            }
            // IPv4-compatible IPv6 (::/96) can embed private IPv4 addresses.
            boolean leadingZero = true;
            for (int i = 0; i < 12; i++) {
                if (ip[i] != 0) {
                    leadingZero = false;
                    break;
                }
            }
            if (leadingZero) {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates that a webhook URL uses HTTPS and resolves only to public addresses.
     *
     * <p><b>Residual risk:</b> this is a check-time validation. The JDK
     * {@link java.net.http.HttpClient} re-resolves DNS at send time, so a
     * DNS-rebinding attacker could still swap in a private IP between validation
     * and connection. Full IP pinning is not applied because it conflicts with
     * HTTPS certificate hostname verification (webhooks are HTTPS-only). Redirects
     * cannot bypass the scheme/host check because the client uses
     * {@code HttpClient.Redirect.NEVER}.
     */
    public static boolean isValidWebhookUrl(String url) {
        if (url == null || url.isBlank()) return false;
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            return isPublicHost(uri.getHost());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
