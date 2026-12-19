package dev.mozhno.integrations;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@Schema(description = "Request body for creating or updating an integration")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class IntegrationRequest {
    @Schema(description = "Project ID")
    private Integer projectId;

    @Size(max = 50)
    @Schema(description = "Integration type", example = "custom_webhook")
    private String type;

    @Size(max = 255)
    @Schema(description = "Human-readable name", example = "Slack Notifications")
    private String name;

    @Schema(description = "Whether the integration is active; omit on update to keep the current value")
    private Boolean enabled;

    @Schema(description = "Configuration as JSON", nullable = true)
    private String configJson;

    @Schema(description = "Event subscriptions as JSON", nullable = true)
    private String eventSubscriptionsJson;

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }
}