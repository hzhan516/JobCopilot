package io.jobcopilot.resumeassistant.trigger.http.controller.admin;

import io.jobcopilot.resumeassistant.api.admin.dto.PurgeStatusResponse;
import io.jobcopilot.resumeassistant.api.admin.facade.AdminUserFacade;
import io.jobcopilot.resumeassistant.api.common.dto.ApiResponse;
import io.jobcopilot.resumeassistant.trigger.http.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/v1/purges")
@RequiredArgsConstructor
public class AdminPurgeController {

    private final AdminUserFacade adminUserFacade;

    @GetMapping
    public ApiResponse<List<PurgeStatusResponse>> list(@CurrentUser UUID adminUserId) {
        return ApiResponse.success(adminUserFacade.listPurges(adminUserId));
    }

    @PostMapping("/{userId}/verify")
    public ApiResponse<Void> verify(@PathVariable UUID userId, @CurrentUser UUID adminUserId,
                                    @RequestBody VerifyPurgeRequest request) {
        adminUserFacade.verifyPurge(userId, adminUserId, request.password(), request.evidence());
        return ApiResponse.success(null);
    }

    /**
     * @param password the acting administrator's own password
     * @param evidence why the unresolved work can no longer act
     */
    public record VerifyPurgeRequest(String password, String evidence) {
    }
}
