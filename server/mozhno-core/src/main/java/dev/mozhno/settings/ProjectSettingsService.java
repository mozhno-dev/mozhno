package dev.mozhno.settings;

import dev.mozhno.events.DomainEvent;
import dev.mozhno.events.DomainEventPublisher;
import dev.mozhno.exception.BadRequestException;
import dev.mozhno.security.IpWhitelist;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service for managing project-level security settings such as MFA requirement,
 * session timeout, and IP whitelisting.
 */
@Service
@Transactional
public class ProjectSettingsService {
    private final ProjectSettingsRepository repository;
    private final DomainEventPublisher events;

    public ProjectSettingsService(ProjectSettingsRepository repository, DomainEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    /**
     * Retrieves project settings, creating defaults if none exist.
     *
     * @param projectId the project ID
     * @return the project settings
     */
    public ProjectSettings getOrCreate(Integer projectId) {
        if (projectId == null) {
            throw new IllegalArgumentException("projectId must not be null");
        }
        ProjectSettings settings = repository.findByProjectId(projectId);
        if (settings == null) {
            settings = new ProjectSettings();
            settings.setProjectId(projectId);
            settings.setRequireMfa(false);
            settings.setSessionTimeoutHours(24);
            return repository.save(settings);
        }
        return settings;
    }

    /**
     * Updates project security settings.
     *
     * @param projectId the project ID
     * @param request the settings update request
     * @return the updated project settings
     */
    public ProjectSettings update(Integer projectId, ProjectSettingsUpdateRequest request) {
        if (projectId == null) {
            throw new IllegalArgumentException("projectId must not be null");
        }
        ProjectSettings settings = getOrCreate(projectId);
        if (request.getRequireMfa() != null) {
            settings.setRequireMfa(request.getRequireMfa());
        }
        if (request.getSessionTimeoutHours() != null) {
            settings.setSessionTimeoutHours(request.getSessionTimeoutHours());
        }
        if (request.getIpWhitelist() != null) {
            if (!IpWhitelist.isValid(request.getIpWhitelist())) {
                throw new BadRequestException("Invalid IP whitelist format");
            }
            settings.setIpWhitelist(request.getIpWhitelist().isBlank() ? null : request.getIpWhitelist().trim());
        }
        if (request.getAccentColor() != null) {
            String accent = request.getAccentColor().trim();
            if (accent.isEmpty()) {
                settings.setAccentColor(null);
            } else if (!accent.matches("^#[0-9a-fA-F]{6}$")) {
                throw new BadRequestException("Accent color must be a valid hex code (e.g. #3b82f1)");
            } else {
                settings.setAccentColor(accent.toLowerCase());
            }
        }
        ProjectSettings saved = repository.save(settings);
        events.publish(DomainEvent.of(projectId, "project_settings.updated", "project_settings",
            projectId, "Project settings", "Security settings updated"));
        return saved;
    }
}