package dev.mozhno.spi.impl;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import dev.mozhno.auth.UserAuthentication;
import dev.mozhno.security.ApiKeyAuthentication;
import dev.mozhno.security.IpWhitelist;
import dev.mozhno.settings.ProjectSettings;
import dev.mozhno.settings.ProjectSettingsRepository;
import dev.mozhno.spi.AuthenticationProviderSpi;
import dev.mozhno.util.HttpUtils;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;

/**
 * A Spring Security {@link OncePerRequestFilter} that delegates authentication
 * to all registered {@link AuthenticationProviderSpi} implementations.
 *
 * <p>Providers are sorted by {@link AuthenticationProviderSpi#priority() priority}
 * and tried in order on every request. The first provider that both
 * {@link AuthenticationProviderSpi#supports supports} the request and returns a
 * successful authentication sets the {@link SecurityContextHolder SecurityContext}.
 * Subsequent providers are skipped. If no provider authenticates the request,
 * the filter chain continues unauthenticated.
 */
public class DelegatingAuthenticationFilter extends OncePerRequestFilter {

    private final List<AuthenticationProviderSpi> providers;
    private final ProjectSettingsRepository projectSettingsRepository;

    public DelegatingAuthenticationFilter(List<AuthenticationProviderSpi> providers) {
        this(providers, null);
    }

    public DelegatingAuthenticationFilter(List<AuthenticationProviderSpi> providers,
                                          ProjectSettingsRepository projectSettingsRepository) {
        this.providers = providers.stream()
            .sorted(Comparator.comparingInt(AuthenticationProviderSpi::priority))
            .toList();
        this.projectSettingsRepository = projectSettingsRepository;
    }

    /**
     * Iterates through all registered authentication providers in priority order
     * and sets the {@link SecurityContextHolder} on the first successful match.
     *
     * @param request    the incoming HTTP request
     * @param response   the HTTP response
     * @param filterChain the filter chain to continue after authentication
     * @throws ServletException if an error occurs during filtering
     * @throws IOException      if an I/O error occurs
     * @implNote Providers are sorted by priority (lowest first) at construction
     *           time. Authentication stops at the first provider that returns a
     *           non-empty result.
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {

        for (AuthenticationProviderSpi provider : providers) {
            if (provider.supports(request)) {
                var auth = provider.authenticate(request);
                if (auth.isPresent()) {
                    Integer projectId = null;
                    if (auth.get() instanceof UserAuthentication userAuth) {
                        projectId = userAuth.getProjectId();
                    } else if (auth.get() instanceof ApiKeyAuthentication apiKeyAuth) {
                        projectId = apiKeyAuth.getProjectId();
                    }
                    if (projectId != null && projectSettingsRepository != null) {
                        ProjectSettings settings = projectSettingsRepository.findByProjectId(projectId);
                        String whitelist = settings != null ? settings.getIpWhitelist() : null;
                        // Invalid legacy whitelists are ignored (and re-validated on save) to
                        // avoid locking admins out permanently.
                        if (whitelist != null && !whitelist.isBlank() && IpWhitelist.isValid(whitelist)
                                && !IpWhitelist.matches(whitelist, HttpUtils.getClientIp(request))) {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType("application/json");
                            response.getWriter().write("{\"error\":\"IP address is not allowed\",\"code\":\"FORBIDDEN\"}");
                            return;
                        }
                    }
                    SecurityContextHolder.getContext().setAuthentication(auth.get());
                    break;
                }
            }
        }

        filterChain.doFilter(request, response);
    }
}
