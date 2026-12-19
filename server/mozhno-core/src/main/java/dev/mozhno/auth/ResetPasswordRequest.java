package dev.mozhno.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Request payload for resetting a password")
public record ResetPasswordRequest(
    @NotBlank @Size(max = 255)
    @Schema(description = "Password reset token from the email")
    String token,

    @NotBlank @Size(max = 128)
    @Schema(description = "New password")
    String password
) {}
