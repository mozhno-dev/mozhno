package dev.mozhno.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import dev.mozhno.BaseIntegrationTest;
import dev.mozhno.apikeys.ApiKeyRepository;
import dev.mozhno.projects.Project;

import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UserRepositoryTest extends BaseIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    private Integer projectId;

    @BeforeEach
    void createDefaultProject() {
        Project p = new Project();
        p.setName("Default Test Project");
        projectId = projectRepository.save(p).getId();
    }

    @Test
    void findByEmail_shouldReturnUser() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('test@example.com', 'hash123', 'admin', " + projectId + ")");

        User user = userRepository.findByEmail("test@example.com");

        assertNotNull(user);
        assertEquals("test@example.com", user.getEmail());
        assertEquals("hash123", user.getPasswordHash());
        assertEquals("admin", user.getRole());
        assertNotNull(user.getCreatedAt());
    }

    @Test
    void findByEmail_shouldReturnNullForNonExistent() {
        User user = userRepository.findByEmail("nobody@example.com");
        assertNull(user);
    }

    @Test
    void findById_shouldReturnUser() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('byid@example.com', 'hash', 'developer', " + projectId + ")");
        Integer id = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'byid@example.com'", Integer.class);

        User user = userRepository.findById(id);

        assertNotNull(user);
        assertEquals("byid@example.com", user.getEmail());
        assertEquals("developer", user.getRole());
    }

    @Test
    void findById_shouldReturnNullForNonExistent() {
        User user = userRepository.findById(9999);
        assertNull(user);
    }

    @Test
    void existsByEmail_shouldReturnTrue() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('exists@example.com', 'hash', 'viewer', " + projectId + ")");
        assertTrue(userRepository.existsByEmail("exists@example.com"));
    }

    @Test
    void existsByEmail_shouldReturnFalse() {
        assertFalse(userRepository.existsByEmail("missing@example.com"));
    }

    @Test
    void findAllByIds_shouldReturnUsers() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, name, role, project_id) VALUES ('a@test.com', 'h1', 'Alice', 'admin', " + projectId + ")");
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, name, role, project_id) VALUES ('b@test.com', 'h2', 'Bob', 'developer', " + projectId + ")");
        Integer id1 = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'a@test.com'", Integer.class);
        Integer id2 = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'b@test.com'", Integer.class);

        List<User> result = userRepository.findAllByIds(List.of(id1, id2));

        assertEquals(2, result.size());
        assertTrue(result.stream().anyMatch(u -> "Alice".equals(u.getName())));
        assertTrue(result.stream().anyMatch(u -> "Bob".equals(u.getName())));
    }

    @Test
    void findAllByIds_shouldReturnEmptyForEmptyList() {
        List<User> result = userRepository.findAllByIds(List.of());
        assertTrue(result.isEmpty());
    }

    @Test
    void findAllByIds_shouldReturnEmptyForNull() {
        List<User> result = userRepository.findAllByIds(null);
        assertTrue(result.isEmpty());
    }

    @Test
    void findAllByIds_shouldReturnOnlyMatchingUsers() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, name, role, project_id) VALUES ('match@test.com', 'h1', 'Match', 'admin', " + projectId + ")");
        Integer id = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'match@test.com'", Integer.class);

        List<User> result = userRepository.findAllByIds(List.of(id, 99999));

        assertEquals(1, result.size());
        assertEquals("Match", result.get(0).getName());
    }

    @Test
    void save_shouldPersistAndReadBackCreatedBy() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('by-creator@test.com', 'h1', 'admin', " + projectId + ")");
        Integer creatorId = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'by-creator@test.com'", Integer.class);

        User child = new User();
        child.setEmail("child@test.com");
        child.setPasswordHash("hash");
        child.setName("Child");
        child.setRole("developer");
        child.setStatus("active");
        child.setLocale("en");
        child.setCreatedBy(creatorId);
        child.setProjectId(projectId);

        User saved = userRepository.save(child);
        assertNotNull(saved.getId());
        assertEquals(creatorId, saved.getCreatedBy());

        User reloaded = userRepository.findById(saved.getId());
        assertEquals(creatorId, reloaded.getCreatedBy());
    }

    @Test
    void countByProjectId_shouldCountOnlyUsersOfProject() {
        Project project = new Project();
        project.setName("Count Project");
        Integer projectId = projectRepository.save(project).getId();

        Project other = new Project();
        other.setName("Other Count Project");
        Integer otherProjectId = projectRepository.save(other).getId();

        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, project_id) VALUES (?, ?, ?, ?)",
            "count-a@test.com", "h1", "admin", projectId);
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, project_id) VALUES (?, ?, ?, ?)",
            "count-b@test.com", "h2", "viewer", projectId);
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, project_id) VALUES (?, ?, ?, ?)",
            "count-c@test.com", "h3", "viewer", otherProjectId);

        assertEquals(2, userRepository.countByProjectId(projectId));
        assertEquals(1, userRepository.countByProjectId(otherProjectId));
        assertEquals(0, userRepository.countByProjectId(99999));
    }

    @Test
    void countActiveAdminsByProjectId_shouldCountOnlyActiveAdminsOfProjectExcludingUser() {
        Project project = new Project();
        project.setName("Admin Count Project");
        Integer projectId = projectRepository.save(project).getId();

        Project other = new Project();
        other.setName("Other Admin Count Project");
        Integer otherProjectId = projectRepository.save(other).getId();

        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, status, project_id) VALUES (?, ?, ?, ?, ?)",
            "admins-active-a@test.com", "h1", "admin", "active", projectId);
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, status, project_id) VALUES (?, ?, ?, ?, ?)",
            "admins-active-b@test.com", "h2", "admin", "active", projectId);
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, status, project_id) VALUES (?, ?, ?, ?, ?)",
            "admins-suspended@test.com", "h3", "admin", "suspended", projectId);
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, status, project_id) VALUES (?, ?, ?, ?, ?)",
            "admins-developer@test.com", "h4", "developer", "active", projectId);
        jdbcTemplate.update(
            "INSERT INTO users (email, password_hash, role, status, project_id) VALUES (?, ?, ?, ?, ?)",
            "admins-other-project@test.com", "h5", "admin", "active", otherProjectId);

        Integer excludedId = jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE email = 'admins-active-b@test.com'", Integer.class);

        assertEquals(1, userRepository.countActiveAdminsByProjectId(projectId, excludedId));
        assertEquals(2, userRepository.countActiveAdminsByProjectId(projectId, -1));
        assertEquals(1, userRepository.countActiveAdminsByProjectId(otherProjectId, -1));
        assertEquals(0, userRepository.countActiveAdminsByProjectId(99999, -1));
    }

    @Test
    void touchActivity_whenNeverActive_setsTimestamp() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('touch-new@test.com', 'h', 'admin', " + projectId + ")");
        Integer id = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'touch-new@test.com'", Integer.class);

        userRepository.touchActivity(id);

        assertNotNull(userRepository.findById(id).getLastActiveAt());
    }

    @Test
    void touchActivity_withinWindow_isThrottled() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('touch-hot@test.com', 'h', 'admin', " + projectId + ")");
        Integer id = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'touch-hot@test.com'", Integer.class);

        userRepository.touchActivity(id);
        java.sql.Timestamp first = jdbcTemplate.queryForObject(
            "SELECT last_active_at FROM users WHERE id = ?", java.sql.Timestamp.class, id);

        userRepository.touchActivity(id);
        java.sql.Timestamp second = jdbcTemplate.queryForObject(
            "SELECT last_active_at FROM users WHERE id = ?", java.sql.Timestamp.class, id);

        assertEquals(first, second);
    }

    @Test
    void touchActivity_afterWindow_updates() {
        jdbcTemplate.execute("INSERT INTO users (email, password_hash, role, project_id) VALUES ('touch-cold@test.com', 'h', 'admin', " + projectId + ")");
        Integer id = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = 'touch-cold@test.com'", Integer.class);
        jdbcTemplate.update(
            "UPDATE users SET last_active_at = CURRENT_TIMESTAMP - INTERVAL '10 minutes' WHERE id = ?", id);

        userRepository.touchActivity(id);

        java.sql.Timestamp updated = jdbcTemplate.queryForObject(
            "SELECT last_active_at FROM users WHERE id = ?", java.sql.Timestamp.class, id);
        assertTrue(updated.toInstant().isAfter(Instant.now().minus(5, ChronoUnit.MINUTES)));
    }

    @Test
    void touchActivity_unknownUser_isNoOp() {
        assertDoesNotThrow(() -> userRepository.touchActivity(99999));
    }
}