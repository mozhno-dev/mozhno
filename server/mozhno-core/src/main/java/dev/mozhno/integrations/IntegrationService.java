package dev.mozhno.integrations;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mozhno.events.DomainEvent;
import dev.mozhno.events.DomainEventPublisher;
import dev.mozhno.exception.BadRequestException;
import dev.mozhno.exception.NotFoundException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * Service for managing third-party integrations (webhooks, Slack, etc.) within a project.
 */
@Service
public class IntegrationService {
    private static final String SUPPORTED_TYPE = "custom_webhook";
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private final IntegrationRepository repository;
    private final DomainEventPublisher events;

    public IntegrationService(IntegrationRepository repository, DomainEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<Integration> findByProjectId(Integer projectId) {
        return repository.findByProjectId(projectId);
    }

    @Transactional(readOnly = true)
    public Integration findById(Integer id, Integer projectId) {
        Integration integration;
        if (projectId != null) {
            integration = repository.findByIdAndProjectId(id, projectId);
        } else {
            integration = repository.findById(id);
        }
        if (integration == null) throw new NotFoundException("Integration", id);
        return integration;
    }

    @Transactional
    public Integration create(IntegrationRequest request) {
        validateType(request.getType());
        validateName(request.getName());
        String configJson = normalizeConfigJson(request.getConfigJson());
        String subscriptionsJson = normalizeEventSubscriptionsJson(request.getEventSubscriptionsJson());
        validateWebhookConfig(request.getType(), configJson);
        Integration integration = new Integration();
        integration.setProjectId(request.getProjectId());
        integration.setType(request.getType());
        integration.setName(request.getName().trim());
        integration.setEnabled(request.isEnabled());
        integration.setConfigJson(configJson);
        integration.setEventSubscriptionsJson(subscriptionsJson);
        Integration saved = repository.save(integration);
        events.publish(DomainEvent.of(saved.getProjectId(), "integration.created", "integration",
            saved.getId(), saved.getName(), "Type: " + saved.getType()));
        return saved;
    }

    @Transactional
    public Integration update(Integer id, IntegrationRequest request, Integer projectId) {
        Integration integration;
        if (projectId != null) {
            integration = repository.findByIdAndProjectId(id, projectId);
        } else {
            integration = repository.findById(id);
        }
        if (integration == null) throw new NotFoundException("Integration", id);

        if (request.getType() != null) {
            validateType(request.getType());
        }
        boolean changed = false;
        if (request.getName() != null) {
            validateName(request.getName());
            String trimmedName = request.getName().trim();
            if (!trimmedName.equals(integration.getName())) {
                integration.setName(trimmedName);
                changed = true;
            }
        }
        if (request.getEnabled() != null && request.getEnabled() != integration.isEnabled()) {
            integration.setEnabled(request.getEnabled());
            changed = true;
        }
        if (request.getConfigJson() != null) {
            String configJson = normalizeConfigJson(request.getConfigJson());
            if (!configJson.equals(integration.getConfigJson())) {
                validateWebhookConfig(integration.getType(), configJson);
                integration.setConfigJson(configJson);
                changed = true;
            }
        }
        if (request.getEventSubscriptionsJson() != null) {
            String subscriptionsJson = normalizeEventSubscriptionsJson(request.getEventSubscriptionsJson());
            if (!subscriptionsJson.equals(integration.getEventSubscriptionsJson())) {
                integration.setEventSubscriptionsJson(subscriptionsJson);
                changed = true;
            }
        }
        if (!changed) {
            return integration;
        }
        Integration saved = repository.save(integration);
        events.publish(DomainEvent.of(saved.getProjectId(), "integration.updated", "integration",
            saved.getId(), saved.getName(), "Type: " + saved.getType()));
        return saved;
    }

    @Transactional
    public void delete(Integer id, Integer projectId) {
        Integration existing = projectId != null
            ? repository.findByIdAndProjectId(id, projectId)
            : repository.findById(id);
        if (existing == null) throw new NotFoundException("Integration", id);
        int deleted = repository.delete(id, existing.getProjectId());
        if (deleted == 0) throw new NotFoundException("Integration", id);
        events.publish(DomainEvent.of(existing.getProjectId(), "integration.deleted", "integration",
            id, existing.getName(), "Integration deleted"));
    }

    private static void validateType(String type) {
        if (type == null || type.isBlank()) {
            throw new BadRequestException("Integration type is required");
        }
        if (!SUPPORTED_TYPE.equals(type)) {
            throw new BadRequestException("Unsupported integration type: " + type);
        }
    }

    private static void validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new BadRequestException("Integration name is required");
        }
        if (name.length() > 255) {
            throw new BadRequestException("Integration name must not exceed 255 characters");
        }
    }

    private static String normalizeConfigJson(String configJson) {
        if (configJson == null || configJson.isBlank()) {
            return "{}";
        }
        try {
            JsonNode node = objectMapper.readTree(configJson);
            if (node == null || !node.isObject()) {
                throw new BadRequestException("Webhook config must be a JSON object");
            }
        } catch (java.io.IOException e) {
            throw new BadRequestException("Invalid webhook config JSON");
        }
        return configJson;
    }

    private static String normalizeEventSubscriptionsJson(String json) {
        if (json == null || json.isBlank()) {
            return "[]";
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isArray()) {
                throw new BadRequestException("Event subscriptions must be a JSON array");
            }
            for (JsonNode item : node) {
                if (!item.isTextual()) {
                    throw new BadRequestException("Event subscriptions must be strings");
                }
            }
        } catch (java.io.IOException e) {
            throw new BadRequestException("Invalid event subscriptions JSON");
        }
        return json;
    }

    private void validateWebhookConfig(String type, String configJson) {
        if (!SUPPORTED_TYPE.equals(type)) {
            return;
        }
        if (configJson == null || configJson.isBlank()) {
            return;
        }
        try {
            Map<String, Object> config = objectMapper.readValue(configJson, new TypeReference<Map<String, Object>>() {});
            Object urlObj = config.get("url");
            if (urlObj != null) {
                if (!(urlObj instanceof String url)) {
                    throw new BadRequestException("Webhook url must be a string");
                }
                if (!url.isBlank() && !CustomWebhookService.isValidWebhookUrl(url)) {
                    throw new BadRequestException("Invalid webhook URL: must use HTTPS and point to a public host");
                }
            }
        } catch (java.io.IOException e) {
            throw new BadRequestException("Invalid webhook config JSON");
        }
    }
}