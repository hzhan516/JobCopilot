package io.jobcopilot.resumeassistant.trigger.http.security;

import io.jobcopilot.resumeassistant.api.user.dto.TokenValidationResult;
import io.jobcopilot.resumeassistant.api.user.service.AccountStatusService;
import io.jobcopilot.resumeassistant.api.user.service.TokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Stateless JWT filter that extracts bearer tokens and establishes the Spring Security context
 * for every incoming request without server-side session storage.
 * 无状态 JWT 过滤器，从每个请求中提取 Bearer 令牌并建立 Spring Security 上下文，无需服务端会话存储
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private final TokenService tokenService;
    private final AccountStatusService accountStatus;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = extractToken(request);

        if (token == null) {
            filterChain.doFilter(request, response);
            return;
        }

        TokenValidationResult result = tokenService.validateTokenDetailed(token);

        switch (result) {
            case VALID -> {
                String userId = tokenService.getUserIdFromToken(token);
                String role = tokenService.getRoleFromToken(token);

                // Suspension, deletion and role changes apply at once, not when the token expires.
                Optional<String> currentRole;
                try {
                    currentRole = accountStatus.activeRole(userId);
                } catch (RuntimeException e) {
                    // Still refused, but left to escape this surfaces as 403 "forbidden".
                    log.error("Cannot read account status for request: {}", request.getRequestURI(), e);
                    writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                            "Service unavailable / 服务暂时不可用");
                    return;
                }
                if (currentRole.isEmpty()) {
                    log.warn("Rejected token of inactive account for request: {}", request.getRequestURI());
                    writeUnauthorizedResponse(response, "Account inactive / 账号不可用");
                    return;
                }
                // The outdated token authorizes nothing; a refresh can lower the role but a promotion needs a new sign-in.
                if (!currentRole.get().equals(role)) {
                    log.warn("Rejected token with outdated role for request: {}", request.getRequestURI());
                    writeUnauthorizedResponse(response, "Session outdated / 会话已过期");
                    return;
                }

                // propagate user identity to downstream resolvers via request attributes | 通过请求属性将用户身份传递给下游解析器
                request.setAttribute("userId", userId);

                // bridge JWT to Spring Security context with role-based authority for RBAC
                // 将 JWT 桥接到 Spring Security 上下文，附带角色权限以支持 RBAC
                var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(userId, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);

                log.debug("JWT authentication successful for user: {}, role: {}", userId, role);
                filterChain.doFilter(request, response);
            }
            case EXPIRED -> {
                log.warn("JWT token expired for request: {}", request.getRequestURI());
                writeUnauthorizedResponse(response, "Token expired / Token 已过期");
            }
            case INVALID -> {
                log.warn("Invalid JWT token for request: {}", request.getRequestURI());
                writeUnauthorizedResponse(response, "Invalid token / Token 无效");
            }
        }
    }

    private void writeUnauthorizedResponse(HttpServletResponse response, String message) throws IOException {
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, message);
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(String.format("{\"code\":%d,\"message\":\"%s\"}", status, message));
    }

    private String extractToken(HttpServletRequest request) {
        String header = request.getHeader(AUTHORIZATION_HEADER);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            return header.substring(BEARER_PREFIX.length());
        }
        return null;
    }
}
