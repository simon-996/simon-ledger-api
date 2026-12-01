package com.simon.ledger.controller;

import com.simon.ledger.common.Result;
import com.simon.ledger.dto.req.AdminLoginReq;
import com.simon.ledger.dto.req.AdminAccountDeletionReq;
import com.simon.ledger.dto.req.AdminAiAccessReq;
import com.simon.ledger.dto.req.AdminAiKillSwitchReq;
import com.simon.ledger.dto.resp.AdminAiUsageResp;
import com.simon.ledger.dto.resp.AdminAuditLogResp;
import com.simon.ledger.dto.resp.AdminAccountDeletionPreviewResp;
import com.simon.ledger.dto.resp.AdminDashboardResp;
import com.simon.ledger.dto.resp.AdminLedgerRecordResp;
import com.simon.ledger.dto.resp.AdminLoginResp;
import com.simon.ledger.dto.resp.AdminSystemHealthResp;
import com.simon.ledger.dto.resp.AdminUserRecordResp;
import com.simon.ledger.dto.resp.AdminUserResp;
import com.simon.ledger.dto.resp.PageResp;
import com.simon.ledger.service.AdminService;
import com.simon.ledger.service.impl.AdminAccountDeletionService;
import com.simon.ledger.service.impl.AdminAccountDeletionExecutor;
import com.simon.ledger.service.impl.AuthRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin")
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AdminService adminService;
    private final AdminAccountDeletionService accountDeletionService;
    private final AdminAccountDeletionExecutor accountDeletionExecutor;
    private final AuthRateLimiter authRateLimiter;

    @Operation(summary = "后台登录")
    @PostMapping("/auth/login")
    public Result<AdminLoginResp> login(
            @Valid @RequestBody AdminLoginReq req,
            HttpServletRequest request
    ) {
        authRateLimiter.checkAdminLogin(request, req.getAccount());
        return Result.ok(adminService.login(req));
    }

    @Operation(summary = "后台退出")
    @PostMapping("/auth/logout")
    public Result<Void> logout() {
        adminService.logout();
        return Result.ok();
    }

    @Operation(summary = "当前后台用户")
    @GetMapping("/auth/me")
    public Result<AdminUserResp> me() {
        return Result.ok(adminService.me());
    }

    @Operation(summary = "后台总览")
    @GetMapping("/dashboard")
    public Result<AdminDashboardResp> dashboard() {
        return Result.ok(adminService.dashboard());
    }

    @Operation(summary = "后台用户列表")
    @GetMapping("/users")
    public Result<PageResp<AdminUserRecordResp>> users(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean aiEnabled,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize
    ) {
        return Result.ok(adminService.users(keyword, aiEnabled, page, pageSize));
    }

    @Operation(summary = "设置用户 AI 记账权限")
    @PutMapping("/users/{uuid}/ai-bookkeeping-access")
    public Result<Void> setAiBookkeepingAccess(@PathVariable String uuid, @Valid @RequestBody AdminAiAccessReq req) {
        adminService.setAiBookkeepingAccess(uuid, req.getEnabled());
        return Result.ok();
    }

    @Operation(summary = "AI 今日用量与熔断状态")
    @GetMapping("/ai-usage")
    public Result<AdminAiUsageResp> aiUsage() {
        return Result.ok(adminService.aiUsage());
    }

    @Operation(summary = "设置 AI 全局熔断开关")
    @PutMapping("/ai-config/kill-switch")
    public Result<Void> setAiKillSwitch(@Valid @RequestBody AdminAiKillSwitchReq req) {
        adminService.setAiKillSwitch(req.getEnabled());
        return Result.ok();
    }

    @Operation(summary = "账号删除预览")
    @GetMapping("/users/{uuid}/deletion-preview")
    public Result<AdminAccountDeletionPreviewResp> deletionPreview(@PathVariable String uuid) {
        return Result.ok(accountDeletionService.preview(uuid));
    }

    @Operation(summary = "永久删除云端账号")
    @DeleteMapping("/users/{uuid}")
    public Result<Void> deleteUser(@PathVariable String uuid, @Valid @RequestBody AdminAccountDeletionReq req) {
        accountDeletionExecutor.delete(uuid, req);
        return Result.ok();
    }

    @Operation(summary = "后台账本列表")
    @GetMapping("/ledgers")
    public Result<PageResp<AdminLedgerRecordResp>> ledgers(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize
    ) {
        return Result.ok(adminService.ledgers(keyword, page, pageSize));
    }

    @Operation(summary = "后台审计日志")
    @GetMapping("/audit-logs")
    public Result<PageResp<AdminAuditLogResp>> auditLogs(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize
    ) {
        return Result.ok(adminService.auditLogs(page, pageSize));
    }

    @Operation(summary = "后台系统健康")
    @GetMapping("/system/health")
    public Result<AdminSystemHealthResp> systemHealth() {
        return Result.ok(adminService.systemHealth());
    }
}
