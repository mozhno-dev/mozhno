package dev.mozhno.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Periodically deletes expired refresh, invite and password-reset tokens.
 */
@Service
public class TokenCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(TokenCleanupJob.class);

    private final RefreshTokenRepository refreshTokenRepository;
    private final InviteTokenRepository inviteTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;

    public TokenCleanupJob(RefreshTokenRepository refreshTokenRepository,
                           InviteTokenRepository inviteTokenRepository,
                           PasswordResetTokenRepository passwordResetTokenRepository) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.inviteTokenRepository = inviteTokenRepository;
        this.passwordResetTokenRepository = passwordResetTokenRepository;
    }

    @Scheduled(cron = "0 15 3 * * ?")
    public void cleanupExpiredTokens() {
        Instant now = Instant.now();
        refreshTokenRepository.deleteExpired(now);
        inviteTokenRepository.deleteExpired(now);
        passwordResetTokenRepository.deleteExpired(now);
        log.debug("Expired auth tokens purged");
    }
}
