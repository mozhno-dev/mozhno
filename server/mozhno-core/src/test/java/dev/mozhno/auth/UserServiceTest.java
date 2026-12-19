package dev.mozhno.auth;

import dev.mozhno.events.DomainEventPublisher;
import dev.mozhno.exception.ConflictException;
import dev.mozhno.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    private static final Integer PROJECT_ID = 7;

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private DomainEventPublisher events;
    @Mock private RefreshTokenService refreshTokenService;

    private UserService userService;

    @BeforeEach
    void setUp() {
        userService = new UserService(userRepository, passwordEncoder, events, refreshTokenService);
    }

    private User projectUser(int id, String role, Integer projectId) {
        User user = new User();
        user.setId(id);
        user.setRole(role);
        user.setStatus("active");
        user.setProjectId(projectId);
        return user;
    }

    @Test
    void findById_shouldReturnUserInProject() {
        User user = projectUser(1, "developer", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);

        UserDto dto = userService.findById(1, PROJECT_ID);

        assertEquals(1, dto.id());
    }

    @Test
    void findById_shouldThrowWhenUserInAnotherProject() {
        when(userRepository.findById(1)).thenReturn(projectUser(1, "developer", 8));

        assertThrows(NotFoundException.class, () -> userService.findById(1, PROJECT_ID));
    }

    @Test
    void findById_shouldThrowWhenUserHasNoProject() {
        when(userRepository.findById(1)).thenReturn(projectUser(1, "developer", null));

        assertThrows(NotFoundException.class, () -> userService.findById(1, PROJECT_ID));
    }

    @Test
    void delete_shouldAllowAdminDeletionWhenOtherActiveAdminExists() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(1);

        assertDoesNotThrow(() -> userService.delete(1, PROJECT_ID));
        verify(userRepository).delete(1);
    }

    @Test
    void delete_shouldBlockLastActiveAdminDeletion() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(0);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.delete(1, PROJECT_ID));
        assertTrue(ex.getMessage().contains("last active admin"));
        verify(userRepository, never()).delete(anyInt());
    }

    @Test
    void delete_shouldAllowNonAdminDeletionWithoutAdminCheck() {
        User user = projectUser(1, "developer", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);

        assertDoesNotThrow(() -> userService.delete(1, PROJECT_ID));
        verify(userRepository).delete(1);
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
    }

    @Test
    void delete_shouldThrowWhenUserNotFound() {
        when(userRepository.findById(99)).thenReturn(null);

        assertThrows(NotFoundException.class, () -> userService.delete(99, PROJECT_ID));
        verify(userRepository, never()).delete(99);
    }

    @Test
    void delete_shouldThrowWhenUserInAnotherProject() {
        when(userRepository.findById(1)).thenReturn(projectUser(1, "viewer", 8));

        assertThrows(NotFoundException.class, () -> userService.delete(1, PROJECT_ID));
        verify(userRepository, never()).delete(anyInt());
    }

    @Test
    void update_demotingLastActiveAdmin_shouldThrow() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(0);

        UserUpdateRequest request = new UserUpdateRequest(null, "developer", null, null);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.update(1, request, PROJECT_ID));
        assertTrue(ex.getMessage().contains("last active admin"));
        verify(userRepository, never()).save(any());
        verify(refreshTokenService, never()).revokeAllForUser(anyInt());
    }

    @Test
    void update_shouldThrowWhenUserInAnotherProject() {
        when(userRepository.findById(1)).thenReturn(projectUser(1, "viewer", 8));

        UserUpdateRequest request = new UserUpdateRequest(null, "developer", null, null);

        assertThrows(NotFoundException.class, () -> userService.update(1, request, PROJECT_ID));
        verify(userRepository, never()).save(any());
    }

    @Test
    void update_demotingAdminWhenOtherActiveAdminExists_shouldSucceedAndRevokeTokens() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(1);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, "developer", null, null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository).save(any(User.class));
        verify(refreshTokenService).revokeAllForUser(1);
    }

    @Test
    void update_suspendingLastActiveAdmin_shouldThrow() {
        User user = projectUser(1, "admin", PROJECT_ID);
        user.setStatus("active");
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(0);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "suspended", null);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.update(1, request, PROJECT_ID));
        assertTrue(ex.getMessage().contains("last active admin"));
        verify(userRepository, never()).save(any());
        verify(refreshTokenService, never()).revokeAllForUser(anyInt());
    }

    @Test
    void update_suspendingAdminWhenOtherActiveAdminExists_shouldSucceedAndRevokeTokens() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(1);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "suspended", null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository).save(any(User.class));
        verify(refreshTokenService).revokeAllForUser(1);

        InOrder inOrder = inOrder(userRepository);
        inOrder.verify(userRepository).lockProjectForUpdate(PROJECT_ID);
        inOrder.verify(userRepository).countActiveAdminsByProjectId(PROJECT_ID, 1);
    }

    @Test
    void update_promotingNonAdmin_shouldNotCheckLastAdminButRevokeTokens() {
        User user = projectUser(1, "developer", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, "admin", null, null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository).save(any(User.class));
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
        verify(refreshTokenService).revokeAllForUser(1);
    }

    @Test
    void update_statusOnlySuspend_shouldNotTouchRoleOrPasswordButRevokeTokens() {
        User user = projectUser(1, "developer", PROJECT_ID);
        user.setStatus("active");
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "suspended", null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository).save(any(User.class));
        verify(passwordEncoder, never()).encode(anyString());
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
        verify(refreshTokenService).revokeAllForUser(1);
    }

    @Test
    void update_unchangedRoleAndStatus_shouldNotRevokeTokens() {
        User user = projectUser(1, "viewer", PROJECT_ID);
        user.setStatus("active");
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, "viewer", "active", null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository).save(any(User.class));
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
        verify(refreshTokenService, never()).revokeAllForUser(anyInt());
    }

    @Test
    void update_alreadySuspendedAdmin_shouldNotCheckLastAdmin() {
        User user = projectUser(1, "admin", PROJECT_ID);
        user.setStatus("suspended");
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "suspended", null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
        verify(refreshTokenService, never()).revokeAllForUser(anyInt());
    }

    @Test
    void update_deactivatingLastActiveAdminViaInvitedStatus_shouldThrow() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(0);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "invited", null);

        ConflictException ex = assertThrows(ConflictException.class, () -> userService.update(1, request, PROJECT_ID));
        assertTrue(ex.getMessage().contains("last active admin"));
        verify(userRepository, never()).save(any());
        verify(refreshTokenService, never()).revokeAllForUser(anyInt());
    }

    @Test
    void update_deactivatingAdminViaInvitedStatus_shouldSucceedAndRevokeTokens() {
        User user = projectUser(1, "admin", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.countActiveAdminsByProjectId(PROJECT_ID, 1)).thenReturn(1);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "invited", null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository).save(any(User.class));
        verify(refreshTokenService).revokeAllForUser(1);
    }

    @Test
    void update_deactivatingNonAdminViaInvitedStatus_shouldNotCheckLastAdminButRevoke() {
        User user = projectUser(1, "developer", PROJECT_ID);
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, null, "invited", null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository, never()).lockProjectForUpdate(anyInt());
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
        verify(refreshTokenService).revokeAllForUser(1);
    }

    @Test
    void update_demotingSuspendedAdmin_shouldSkipAdminCheckButRevokeTokens() {
        User user = projectUser(1, "admin", PROJECT_ID);
        user.setStatus("suspended");
        when(userRepository.findById(1)).thenReturn(user);
        when(userRepository.save(any(User.class))).thenReturn(user);

        UserUpdateRequest request = new UserUpdateRequest(null, "developer", null, null);

        assertDoesNotThrow(() -> userService.update(1, request, PROJECT_ID));
        verify(userRepository, never()).lockProjectForUpdate(anyInt());
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
        verify(refreshTokenService).revokeAllForUser(1);
    }

    @Test
    void delete_shouldAllowNonActiveAdminDeletionWithoutCheck() {
        User user = projectUser(1, "admin", PROJECT_ID);
        user.setStatus("suspended");
        when(userRepository.findById(1)).thenReturn(user);

        assertDoesNotThrow(() -> userService.delete(1, PROJECT_ID));
        verify(userRepository).delete(1);
        verify(userRepository, never()).lockProjectForUpdate(anyInt());
        verify(userRepository, never()).countActiveAdminsByProjectId(anyInt(), anyInt());
    }

    @Test
    void uploadAvatar_shouldThrowWhenUserInAnotherProject() {
        when(userRepository.findById(1)).thenReturn(projectUser(1, "viewer", 8));
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1, 2, 3});

        assertThrows(NotFoundException.class, () -> userService.uploadAvatar(1, file, PROJECT_ID));
        verify(userRepository, never()).updateAvatarData(anyInt(), any());
    }
}
