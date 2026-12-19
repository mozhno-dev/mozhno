package dev.mozhno.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(description = "Request payload for token refresh")
public record RefreshTokenRequest(
    @NotBlank
    @jakarta.validation.constraints.Size(max = 255)
    @Schema(description = "The raw (unhashed) refresh token")
    String refreshToken
) {}
