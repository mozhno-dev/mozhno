package dev.mozhno.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Request payload for accepting a user invitation")
public record AcceptInviteRequest(
    @NotBlank @Size(max = 255)
    @Schema(description = "Invitation token from the invite email")
    String token,

    @NotBlank @Size(max = 255)
    @Schema(description = "Display name for the new user")
    String name,

    @NotBlank @Size(max = 128)
    @Schema(description = "Password for the new user account")
    String password
) {}
