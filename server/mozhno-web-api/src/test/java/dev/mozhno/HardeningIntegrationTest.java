package dev.mozhno;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mozhno.apikeys.ApiKey;
import dev.mozhno.client.HashUtils;
import dev.mozhno.contexts.ContextDefinition;
import dev.mozhno.contexts.ContextDefinitionRepository;
import dev.mozhno.environments.Environment;
import dev.mozhno.flags.Flag;
import dev.mozhno.flags.FlagRepository;
import dev.mozhno.flags.FlagType;
import dev.mozhno.projects.Project;
import dev.mozhno.security.SecurityProperties;
import dev.mozhno.segments.Segment;
import dev.mozhno.segments.SegmentContextRepository;
import dev.mozhno.segments.SegmentRequest;
import dev.mozhno.segments.SegmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class HardeningIntegrationTest extends BaseIntegrationTest {

    private static final PasswordEncoder FAST_BCRYPT = new BCryptPasswordEncoder(4);

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private SecurityProperties securityProperties;

    @Autowired
    private FlagRepository injectedFlagRepository;

    @Autowired
    private SegmentRepository injectedSegmentRepository;

    @Autowired
    private SegmentContextRepository injectedSegmentContextRepository;

    @Autowired
    private ContextDefinitionRepository injectedContextDefinitionRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MockMvc mockMvc;
    private Integer projectId;
    private Integer adminId;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = MockMvcBuilders
            .webAppContextSetup(webApplicationContext)
            .apply(SecurityMockMvcConfigurers.springSecurity())
            .build();

        Project project = new Project();
        project.setName("Hardening Project");
        projectId = projectRepository.save(project).getId();

        adminId = createUser("hardening-admin@test.com", "admin", "active", "AdminPass1!");
        adminToken = login("hardening-admin@test.com", "AdminPass1!");
    }

    private Integer createUser(String email, String role, String status, String password) {
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, status, project_id) VALUES (?, ?, ?, ?, ?)",
            email, FAST_BCRYPT.encode(password), role, status, projectId);
        return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Integer.class, email);
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("token").asText();
    }

    private String loginResponse(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
        return result.getResponse().getContentAsString();
    }

    private String refreshTokenFrom(String loginResponseJson) throws Exception {
        return objectMapper.readTree(loginResponseJson).get("refreshToken").asText();
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private Integer createEnv(Integer ownerProjectId, String name) {
        Environment env = new Environment();
        env.setProjectId(ownerProjectId);
        env.setName(name);
        return environmentRepository.save(env).getId();
    }

    private Flag createFlag(Integer ownerProjectId, String key) {
        Flag flag = new Flag();
        flag.setProjectId(ownerProjectId);
        flag.setName(key);
        flag.setKey(key);
        flag.setFlagType(FlagType.RELEASE);
        flag.setEnabled(true);
        return injectedFlagRepository.save(flag);
    }

    private ApiKey createApiKey(Integer ownerProjectId, Integer envId, String rawKey) {
        ApiKey key = new ApiKey();
        key.setProjectId(ownerProjectId);
        key.setEnvironmentId(envId);
        key.setName("client key");
        key.setApiKey(rawKey);
        key.setKeyType("SERVER");
        return apiKeyRepository.save(key);
    }

    private ContextDefinition createContextDef(Integer ownerProjectId, String key) {
        ContextDefinition cd = new ContextDefinition();
        cd.setName(key);
        cd.setContextKey(key);
        cd.setProjectId(ownerProjectId);
        return injectedContextDefinitionRepository.save(cd);
    }

    // ---------- Authentication ----------

    @Test
    void failedLoginLockout_persistsAndBlocksCorrectPassword() throws Exception {
        Integer userId = createUser("lockout@test.com", "developer", "active", "LockPass1!");
        int maxAttempts = securityProperties.getMaxFailedLoginAttempts();

        for (int i = 0; i < maxAttempts; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"email\":\"lockout@test.com\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized());
        }

        Timestamp lockedUntil = jdbcTemplate.queryForObject(
            "SELECT locked_until FROM users WHERE id = ?", Timestamp.class, userId);
        assertThat(lockedUntil).isNotNull();

        // Correct password must still be rejected while the lock persists.
        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"lockout@test.com\",\"password\":\"LockPass1!\"}"))
            .andExpect(status().isUnauthorized());

        Timestamp lockedAfter = jdbcTemplate.queryForObject(
            "SELECT locked_until FROM users WHERE id = ?", Timestamp.class, userId);
        assertThat(lockedAfter).isNotNull();
    }

    @Test
    void refreshTokenReuse_revokesFamilyPersistently() throws Exception {
        createUser("reuse-hardening@test.com", "developer", "active", "ReusePass1!");
        String rt1 = refreshTokenFrom(loginResponse("reuse-hardening@test.com", "ReusePass1!"));

        MvcResult refreshed = mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + rt1 + "\"}"))
            .andExpect(status().isOk())
            .andReturn();
        String rt2 = refreshTokenFrom(refreshed.getResponse().getContentAsString());

        // Replay of the rotated token must be rejected...
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + rt1 + "\"}"))
            .andExpect(status().isUnauthorized());

        // ...and the revocation of the whole family must survive the exception rollback.
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + rt2 + "\"}"))
            .andExpect(status().isUnauthorized());

        Integer revoked = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM refresh_tokens WHERE revoked = TRUE", Integer.class);
        assertThat(revoked).isPositive();
    }

    @Test
    void refresh_withEmptyBody_returnsBadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void passwordReset_forSuspendedAccount_isRejected() throws Exception {
        Integer userId = createUser("suspended-reset@test.com", "developer", "suspended", "OldPass123!");
        String originalHash = jdbcTemplate.queryForObject(
            "SELECT password_hash FROM users WHERE id = ?", String.class, userId);
        String rawToken = "suspended-reset-token-raw";
        jdbcTemplate.update(
            "INSERT INTO password_reset_tokens (user_id, token_hash, expires_at) VALUES (?, ?, ?)",
            userId, HashUtils.sha256(rawToken), Timestamp.from(Instant.now().plusSeconds(3600)));

        mockMvc.perform(post("/api/v1/auth/reset-password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + rawToken + "\",\"password\":\"NewPass123!\"}"))
            .andExpect(status().isBadRequest());

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM users WHERE id = ?", String.class, userId))
            .isEqualTo("suspended");
        assertThat(jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, userId))
            .isEqualTo(originalHash);
    }

    @Test
    void adminPasswordChange_revokesRefreshTokens() throws Exception {
        Integer userId = createUser("pwd-admin-change@test.com", "developer", "active", "OldPass123!");
        String refreshToken = refreshTokenFrom(loginResponse("pwd-admin-change@test.com", "OldPass123!"));

        mockMvc.perform(put("/api/v1/users/{id}", userId)
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"NewPass123!\"}"))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void userUpdate_andRoleChange_areAuditedInProjectScopeAndRevokeTokens() throws Exception {
        Integer userId = createUser("audited-user@test.com", "developer", "active", "OldPass123!");
        String refreshToken = refreshTokenFrom(loginResponse("audited-user@test.com", "OldPass123!"));

        mockMvc.perform(put("/api/v1/users/{id}", userId)
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"viewer\"}"))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
            .andExpect(status().isUnauthorized());

        Integer audited = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_log WHERE action = 'user.updated' AND project_id = ?",
            Integer.class, projectId);
        assertThat(audited).isPositive();
    }

    // ---------- Authorization / secrets ----------

    @Test
    void viewer_cannotReadApiKeysOrIntegrations() throws Exception {
        createUser("viewer-secrets@test.com", "viewer", "active", "ViewerPass1!");
        String viewerToken = login("viewer-secrets@test.com", "ViewerPass1!");

        mockMvc.perform(get("/api/v1/api-keys").header("Authorization", bearer(viewerToken)))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/integrations").header("Authorization", bearer(viewerToken)))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/integrations/webhook-limit").header("Authorization", bearer(viewerToken)))
            .andExpect(status().isForbidden());
    }

    @Test
    void apiKey_cannotCallDashboardEndpoints() throws Exception {
        Integer envId = createEnv(projectId, "prod");
        createApiKey(projectId, envId, "dashboard-blocked-api-key-1234567890");

        mockMvc.perform(get("/api/v1/auth/me")
                .header("Authorization", "Bearer dashboard-blocked-api-key-1234567890"))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/projects/logo")
                .header("Authorization", "Bearer dashboard-blocked-api-key-1234567890"))
            .andExpect(status().isForbidden());
    }

    @Test
    void ipWhitelist_isValidatedAndEnforced() throws Exception {
        mockMvc.perform(put("/api/v1/settings")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"requireMfa\":false,\"sessionTimeoutHours\":24,\"ipWhitelist\":\"not-an-ip\"}"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/v1/settings")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"requireMfa\":false,\"sessionTimeoutHours\":24,\"ipWhitelist\":\"127.0.0.1/32\"}"))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/flags").header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk());

        jdbcTemplate.update("UPDATE project_settings SET ip_whitelist = '10.9.9.9' WHERE project_id = ?", projectId);

        mockMvc.perform(get("/api/v1/flags").header("Authorization", bearer(adminToken)))
            .andExpect(status().isForbidden());
    }

    // ---------- Tenancy & strategy validation ----------

    @Test
    void strategyRejectsForeignReferencesAndInvalidPayloads() throws Exception {
        Integer envA = createEnv(projectId, "prod-a");
        Flag flagA = createFlag(projectId, "flag-a");
        ContextDefinition cdA = createContextDef(projectId, "plan");

        Project projectB = new Project();
        projectB.setName("Other Project");
        Integer projectBId = projectRepository.save(projectB).getId();
        Integer envB = createEnv(projectBId, "prod-b");
        ContextDefinition cdB = createContextDef(projectBId, "secret");

        // Foreign environment
        mockMvc.perform(post("/api/v1/flags/{flagId}/strategies", flagA.getId())
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"environmentId\":" + envB + ",\"enabled\":true}"))
            .andExpect(status().isBadRequest());

        // Foreign context definition
        mockMvc.perform(post("/api/v1/flags/{flagId}/strategies", flagA.getId())
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"environmentId\":" + envA + ",\"enabled\":true,\"contextDefinitionId\":" + cdB.getId() + "}"))
            .andExpect(status().isNotFound());

        // Malformed constraints JSON
        String malformed = objectMapper.writeValueAsString(Map.of(
            "environmentId", envA, "enabled", true, "contextValuesJson", "not-json"));
        mockMvc.perform(post("/api/v1/flags/{flagId}/strategies", flagA.getId())
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(malformed))
            .andExpect(status().isBadRequest());

        // Unknown operator
        String unknownOp = objectMapper.writeValueAsString(Map.of(
            "environmentId", envA, "enabled", true, "contextDefinitionId", cdA.getId(),
            "contextValuesJson", "[{\"cd\":" + cdA.getId() + ",\"op\":\"bogus\",\"val\":\"x\"}]"));
        mockMvc.perform(post("/api/v1/flags/{flagId}/strategies", flagA.getId())
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(unknownOp))
            .andExpect(status().isBadRequest());

        // Percentage out of range
        String badPercentage = objectMapper.writeValueAsString(Map.of(
            "environmentId", envA, "enabled", true, "percentage", 150.0));
        mockMvc.perform(post("/api/v1/flags/{flagId}/strategies", flagA.getId())
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(badPercentage))
            .andExpect(status().isBadRequest());

        // Missing environment
        mockMvc.perform(post("/api/v1/flags/{flagId}/strategies", flagA.getId())
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void evaluationDoesNotReadForeignSegmentData() throws Exception {
        Integer envA = createEnv(projectId, "prod");
        Flag flagA = createFlag(projectId, "seg-flag");
        createApiKey(projectId, envA, "segment-oracle-key-1234567890");

        Project projectB = new Project();
        projectB.setName("Victim Project");
        Integer projectBId = projectRepository.save(projectB).getId();
        ContextDefinition cdB = createContextDef(projectBId, "country");

        Segment segB = new Segment();
        segB.setProjectId(projectBId);
        segB.setName("Victim Segment");
        segB.setIcon("Users");
        segB.setColor("#6366f1");
        segB = injectedSegmentRepository.save(segB);

        SegmentRequest.ContextEntry entry = new SegmentRequest.ContextEntry();
        entry.setContextDefinitionId(cdB.getId());
        entry.setOperator("in");
        entry.setContextValues("US");
        injectedSegmentContextRepository.saveBatch(segB.getId(), List.of(entry));

        // Simulate legacy/corrupted data: a strategy in project A referencing project B's segment.
        flagStrategyRepository.upsert(flagA.getId(), envA, true, null, null, null, List.of(segB.getId()));

        mockMvc.perform(post("/api/client/evaluate")
                .header("Authorization", "segment-oracle-key-1234567890")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"context\":{\"country\":\"US\"}}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.toggles").isEmpty());

        // The features endpoint must also fail closed instead of exporting an unconstrained segment.
        mockMvc.perform(get("/api/client/features")
                .header("Authorization", "segment-oracle-key-1234567890"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].enabled").value(false));
    }

    @Test
    void featuresEndpoint_failsClosedForMalformedConstraints() throws Exception {
        Integer envId = createEnv(projectId, "prod");
        Flag flag = createFlag(projectId, "broken-flag");
        createApiKey(projectId, envId, "malformed-constraints-key-123456");
        flagStrategyRepository.upsert(flag.getId(), envId, true, null, null, "not-valid-json", null);

        mockMvc.perform(get("/api/client/features")
                .header("Authorization", "malformed-constraints-key-123456"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].enabled").value(false));
    }

    @Test
    void contextDeletion_blockedWhenReferencedInConstraintJson() throws Exception {
        ContextDefinition first = createContextDef(projectId, "first");
        ContextDefinition second = createContextDef(projectId, "second");
        Flag flag = createFlag(projectId, "ctx-json-flag");
        Integer envId = createEnv(projectId, "prod");
        String json = "[{\"cd\":" + first.getId() + ",\"op\":\"in\",\"val\":\"a\"},"
            + "{\"cd\":" + second.getId() + ",\"op\":\"in\",\"val\":\"b\"}]";
        flagStrategyRepository.upsert(flag.getId(), envId, true, null, first.getId(), json, null);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/v1/contexts/{id}", second.getId())
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());
    }

    @Test
    void settingsPartialUpdateAndClearValues() throws Exception {
        mockMvc.perform(put("/api/v1/settings")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"requireMfa\":true,\"sessionTimeoutHours\":48,\"accentColor\":\"#3b82f1\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sessionTimeoutHours").value(48));

        // Partial update with only one field must not reset the others or fail validation.
        mockMvc.perform(put("/api/v1/settings")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"accentColor\":\"\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sessionTimeoutHours").value(48))
            .andExpect(jsonPath("$.requireMfa").value(true))
            .andExpect(jsonPath("$.accentColor").doesNotExist());
    }

    @Test
    void deletingSegmentUsedByStrategy_isRejected() throws Exception {
        Integer envId = createEnv(projectId, "prod");
        Flag flag = createFlag(projectId, "seg-delete-flag");
        ContextDefinition cd = createContextDef(projectId, "country");
        Segment segment = new Segment();
        segment.setProjectId(projectId);
        segment.setName("Used Segment");
        segment.setIcon("Users");
        segment.setColor("#6366f1");
        segment = injectedSegmentRepository.save(segment);
        SegmentRequest.ContextEntry entry = new SegmentRequest.ContextEntry();
        entry.setContextDefinitionId(cd.getId());
        entry.setOperator("in");
        entry.setContextValues("US");
        injectedSegmentContextRepository.saveBatch(segment.getId(), List.of(entry));
        flagStrategyRepository.upsert(flag.getId(), envId, true, null, null, null, List.of(segment.getId()));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/v1/segments/{id}", segment.getId())
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());
    }

    @Test
    void contextDuplicateKey_returnsConflict() throws Exception {
        mockMvc.perform(post("/api/v1/contexts")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"First\",\"key\":\"dup-key\",\"description\":\"d\"}"))
            .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/contexts")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Second\",\"key\":\"dup-key\",\"description\":\"d\"}"))
            .andExpect(status().isConflict());
    }

    // ---------- Validation / error handling ----------

    @Test
    void flagKeyUpdateIsPersistedAndDuplicateIsConflict() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/flags")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Flag A\",\"key\":\"key-a\"}"))
            .andExpect(status().isCreated())
            .andReturn();
        Integer flagId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asInt();

        mockMvc.perform(put("/api/v1/flags/{id}", flagId)
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Flag A\",\"key\":\"key-b\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.key").value("key-b"));

        mockMvc.perform(get("/api/v1/flags/{id}", flagId)
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.key").value("key-b"));

        mockMvc.perform(post("/api/v1/flags")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Duplicate\",\"key\":\"key-b\"}"))
            .andExpect(status().isConflict());
    }

    @Test
    void tagValidation_rejectsInvalidColor() throws Exception {
        mockMvc.perform(post("/api/v1/tags")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"team\",\"color\":\"red\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/tags")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"team\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/tags")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"team\",\"color\":\"#00AA00\"}"))
            .andExpect(status().isCreated());
    }

    @Test
    void badQueryParamsAndAuditPagination_returnBadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/flags/by-environment")
                .param("environmentId", "not-a-number")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/audit").param("page", "-1")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/audit").param("size", "500")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/audit").param("dateFrom", "not-a-date")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/audit").param("page", "0").param("size", "10")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/flags")
                .param("page", "2147483647").param("size", "50")
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isBadRequest());
    }

    @Test
    void clientMetrics_rejectNegativeAndNullEntries_andLongHeadersAreTruncated() throws Exception {
        Integer envId = createEnv(projectId, "prod");
        createFlag(projectId, "metrics-flag");
        createApiKey(projectId, envId, "metrics-validation-key-1234567890");

        mockMvc.perform(post("/api/client/metrics")
                .header("Authorization", "metrics-validation-key-1234567890")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"evaluations\":{\"metrics-flag\":{\"t\":-1,\"f\":2}}}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/client/metrics")
                .header("Authorization", "metrics-validation-key-1234567890")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"evaluations\":{\"metrics-flag\":null}}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/client/metrics")
                .header("Authorization", "metrics-validation-key-1234567890")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"evaluations\":{\"metrics-flag\":{\"t\":1,\"f\":2}}}"))
            .andExpect(status().isAccepted());

        mockMvc.perform(get("/api/client/features")
                .header("Authorization", "metrics-validation-key-1234567890")
                .header("X-Mozhno-App-Name", "a".repeat(300))
                .header("X-Mozhno-Instance-Id", "i".repeat(300))
                .header("X-Mozhno-Sdk-Type", "t".repeat(50))
                .header("X-Mozhno-Sdk-Version", "v".repeat(100)))
            .andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject(
            "SELECT LENGTH(app_name) FROM client_instances WHERE project_id = ? ORDER BY id DESC LIMIT 1",
            Integer.class, projectId)).isEqualTo(128);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT LENGTH(instance_id) FROM client_instances WHERE project_id = ? ORDER BY id DESC LIMIT 1",
            Integer.class, projectId)).isEqualTo(128);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT LENGTH(app_type) FROM client_instances WHERE project_id = ? ORDER BY id DESC LIMIT 1",
            Integer.class, projectId)).isEqualTo(16);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT LENGTH(sdk_version) FROM client_instances WHERE project_id = ? ORDER BY id DESC LIMIT 1",
            Integer.class, projectId)).isEqualTo(32);
    }

    @Test
    void integrationValidation_andPartialUpdateSemantics() throws Exception {
        mockMvc.perform(post("/api/v1/integrations")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"custom_webhook\",\"name\":\"wh\",\"enabled\":true,\"configJson\":\"{\\\"url\\\":123}\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/integrations")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"wh\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/integrations")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"slack\",\"name\":\"wh\"}"))
            .andExpect(status().isBadRequest());

        MvcResult created = mockMvc.perform(post("/api/v1/integrations")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"custom_webhook\",\"name\":\"wh2\",\"enabled\":true}"))
            .andExpect(status().isCreated())
            .andReturn();
        Integer id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asInt();

        mockMvc.perform(put("/api/v1/integrations/{id}", id)
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"renamed\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("renamed"));

        mockMvc.perform(put("/api/v1/integrations/{id}", id)
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"bogus\"}"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/integrations/{id}", id)
                .header("Authorization", bearer(adminToken)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(true));
    }

    @Test
    void environmentLimit_isEnforced() throws Exception {
        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(post("/api/v1/environments")
                    .header("Authorization", bearer(adminToken))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"env-" + i + "\"}"))
                .andExpect(status().isCreated());
        }
        mockMvc.perform(post("/api/v1/environments")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"env-4\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void apiKeyKeyType_isValidatedAndNormalized() throws Exception {
        Integer envId = createEnv(projectId, "prod");
        mockMvc.perform(post("/api/v1/api-keys")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"bad\",\"environmentId\":" + envId + ",\"keyType\":\"bogus\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/api-keys")
                .header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"front\",\"environmentId\":" + envId + ",\"keyType\":\"frontend\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.keyType").value("FRONTEND"));
    }
}
