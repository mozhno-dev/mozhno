package dev.mozhno.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ClientInstanceService {
    private static final Logger log = LoggerFactory.getLogger(ClientInstanceService.class);

    private final ClientInstanceRepository repository;
    private final int retentionDays;

    public ClientInstanceService(ClientInstanceRepository repository,
                                 ClientProperties clientProperties) {
        this.repository = repository;
        this.retentionDays = clientProperties.getInstanceRetentionDays();
    }

    public Long record(Integer projectId, Integer environmentId, Integer apiKeyId,
                       String appName, String instanceId, String appType, String keyType) {
        return record(projectId, environmentId, apiKeyId, appName, instanceId, appType, null, keyType);
    }

    public Long record(Integer projectId, Integer environmentId, Integer apiKeyId,
                       String appName, String instanceId, String appType, String sdkVersion, String keyType) {
        String safeAppName = truncate(appName, 128);
        String safeInstanceId = truncate(instanceId, 128);
        if (safeAppName == null || safeInstanceId == null) return null;
        String safeAppType = truncate(appType, 16);
        if (safeAppType == null) safeAppType = "unknown";
        String safeSdkVersion = truncate(sdkVersion, 32);
        String safeKeyType = truncate(keyType, 16);
        if (safeKeyType == null) safeKeyType = "SERVER";
        return repository.upsert(projectId, environmentId, apiKeyId,
            safeAppName, safeInstanceId, safeAppType, safeSdkVersion, safeKeyType);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }

    public List<ClientInstance> getInstances(Integer projectId, Integer environmentId) {
        if (environmentId != null) {
            return repository.findByProjectIdAndEnvironmentId(projectId, environmentId);
        }
        return repository.findByProjectId(projectId);
    }

    @Scheduled(cron = "0 30 3 * * ?")
    public void purgeOldInstances() {
        int deleted = repository.deleteOlderThan(retentionDays);
        if (deleted > 0) {
            log.info("Purged {} client instances older than {} days", deleted, retentionDays);
        }
    }
}
