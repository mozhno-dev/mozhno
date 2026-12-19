package dev.mozhno.spi.impl;

import org.springframework.stereotype.Component;
import dev.mozhno.spi.QuotaSpi;

/**
 * No-operation {@link QuotaSpi} implementation that allows all resource
 * creation without limits.
 *
 * <p>This is the community-edition quota provider. All quota checks return
 * {@link Allowed} unconditionally. Audit retention is governed by the
 * {@code mozhno.audit.retention-days} setting (this provider imposes no cap).
 * Licensed editions may replace this with a provider that enforces
 * tier-based limits on flags, segments, contexts, users, and API keys.
 */
@Component
public class NoOpQuotaProvider implements QuotaSpi {

    /**
     * Checks whether a new feature flag can be created in the given project.
     *
     * @param projectId the project identifier
     * @return always {@link Allowed}
     * @implNote The OSS implementation always allows flag creation without
     *           any limit.
     */
    @Override
    public QuotaResult canCreateFlag(Integer projectId) {
        return new Allowed();
    }

    /**
     * Checks whether a new segment can be created in the given project.
     *
     * @param projectId the project identifier
     * @return always {@link Allowed}
     * @implNote The OSS implementation always allows segment creation without
     *           any limit.
     */
    @Override
    public QuotaResult canCreateSegment(Integer projectId) {
        return new Allowed();
    }

    /**
     * Checks whether a new context can be created in the given project.
     *
     * @param projectId the project identifier
     * @return always {@link Allowed}
     * @implNote The OSS implementation always allows context creation without
     *           any limit.
     */
    @Override
    public QuotaResult canCreateContext(Integer projectId) {
        return new Allowed();
    }

    /**
     * Checks whether a new environment can be created in the given project.
     *
     * @param projectId the project identifier
     * @return always {@link Allowed}
     * @implNote The OSS implementation always allows environment creation
     *           without any limit.
     */
    @Override
    public QuotaResult canCreateEnvironment(Integer projectId) {
        return new Allowed();
    }

    /**
     * Checks whether a new user can be created in the given project.
     *
     * @param projectId the project identifier
     * @return always {@link Allowed}
     * @implNote The OSS implementation always allows user creation without
     *           any limit.
     */
    @Override
    public QuotaResult canCreateUser(Integer projectId) {
        return new Allowed();
    }

    /**
     * Checks whether a new API key can be created in the given project.
     *
     * @param projectId the project identifier
     * @return always {@link Allowed}
     * @implNote The OSS implementation always allows API key creation without
     *           any limit.
     */
    @Override
    public QuotaResult canCreateApiKey(Integer projectId) {
        return new Allowed();
    }

    /**
     * Returns the maximum number of days audit records may be retained.
     *
     * @param projectId the project identifier
     * @return {@link Integer#MAX_VALUE} — the OSS edition imposes no quota cap;
     *         the actual retention comes from {@code mozhno.audit.retention-days}
     * @implNote Licensed editions may return a smaller cap that overrides the
     *           configured retention.
     */
    @Override
    public int getAuditRetentionDays(Integer projectId) {
        return Integer.MAX_VALUE;
    }
}
