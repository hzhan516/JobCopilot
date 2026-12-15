package io.jobcopilot.resumeassistant.trigger.http.controller.user;

import io.jobcopilot.resumeassistant.api.common.dto.ApiResponse;
import io.jobcopilot.resumeassistant.api.user.dto.request.UpdateAvatarRequest;
import io.jobcopilot.resumeassistant.api.user.dto.request.UpdateProfileRequest;
import io.jobcopilot.resumeassistant.api.user.dto.response.ProfileResponse;
import io.jobcopilot.resumeassistant.api.user.dto.request.DeleteAccountRequest;
import io.jobcopilot.resumeassistant.api.user.facade.AccountFacade;
import io.jobcopilot.resumeassistant.api.user.facade.ProfileFacade;
import io.jobcopilot.resumeassistant.trigger.http.security.CurrentUser;
import io.jobcopilot.resumeassistant.api.user.dto.response.PurgeProgressResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 用户资料控制器
 * User profile controller
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@Validated
public class ProfileController {

    private static final String PROGRESS_COOKIE = "purgeProgress";
    private static final int PROGRESS_TOKEN_BYTES = 32;
    private static final Pattern PROGRESS_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Duration PROGRESS_LIFETIME = Duration.ofHours(24);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ProfileFacade profileFacade;
    private final AccountFacade accountFacade;

    /**
     * 获取当前登录用户的个人资料
     * Get current logged-in user's profile
     */
    @GetMapping("/v1/profile")
    public ApiResponse<ProfileResponse> getProfile(
            @CurrentUser UUID userId) {
        log.info("User {} fetching profile", userId);
        ProfileResponse response = profileFacade.getProfile(userId);
        return ApiResponse.success(response);
    }

    /**
     * 更新个人资料
     * Update profile
     */
    @PutMapping("/v1/profile")
    public ApiResponse<ProfileResponse> updateProfile(
            @CurrentUser UUID userId,
            @Validated @RequestBody UpdateProfileRequest request) {
        log.info("User {} updating profile", userId);
        ProfileResponse response = profileFacade.updateProfile(userId, request);
        return ApiResponse.success(response);
    }

    /**
     * 更新头像 URL
     * Update avatar URL
     */
    @PutMapping("/v1/profile/avatar")
    public ApiResponse<ProfileResponse> updateAvatar(
            @CurrentUser UUID userId,
            @Validated @RequestBody UpdateAvatarRequest request) {
        log.info("User {} updating avatar", userId);
        ProfileResponse response = profileFacade.updateAvatar(userId, request);
        return ApiResponse.success(response);
    }

    @GetMapping("/v1/profile/account/deletion-availability")
    public ApiResponse<Boolean> deletionAvailability() {
        return ApiResponse.success(accountFacade.purgeAvailable());
    }

    /**
     * Hands out the secret that will follow a deletion before it is requested, so losing the deletion's
     * response does not lose the progress.
     */
    @PostMapping("/v1/profile/account/progress-ticket")
    public ResponseEntity<ApiResponse<Void>> progressTicket(@CurrentUser UUID userId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, progressCookie(newProgressToken()))
                .body(ApiResponse.success(null));
    }

    /**
     * Accepts the permanent deletion of the caller's account after the caller types their own email.
     */
    @DeleteMapping("/v1/profile/account")
    public ResponseEntity<ApiResponse<Void>> deleteAccount(
            @CurrentUser UUID userId,
            @CookieValue(name = PROGRESS_COOKIE, required = false) String ticket,
            @RequestBody DeleteAccountRequest request,
            HttpServletRequest httpRequest) {
        log.info("User {} deleting own account", userId);
        String token = ticket != null && PROGRESS_TOKEN.matcher(ticket).matches() ? ticket : newProgressToken();
        accountFacade.deleteOwnAccount(userId, request.email(), token);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, progressCookie(token),
                        AuthController.clearRefreshTokenCookie(httpRequest.isSecure()))
                .body(ApiResponse.success(null));
    }

    /** Public: the account can no longer sign in, so only the secret cookie identifies the task. */
    @GetMapping("/v1/profile/account/progress")
    public ResponseEntity<ApiResponse<PurgeProgressResponse>> deletionProgress(
            @CookieValue(name = PROGRESS_COOKIE, required = false) String token) {
        Optional<PurgeProgressResponse> progress = token == null ? Optional.empty() : accountFacade.progress(token);
        return progress
                .map(found -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .body(ApiResponse.success(found)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore())
                        .body(ApiResponse.error(HttpStatus.NOT_FOUND.value(), "Not found", null)));
    }

    private static String newProgressToken() {
        byte[] bytes = new byte[PROGRESS_TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // Secure always: browsers treat http://localhost as a secure context, and nothing else should carry it.
    private static String progressCookie(String token) {
        return ResponseCookie.from(PROGRESS_COOKIE, token)
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path("/api/v1/profile/account")
                .maxAge(PROGRESS_LIFETIME)
                .build()
                .toString();
    }
}
