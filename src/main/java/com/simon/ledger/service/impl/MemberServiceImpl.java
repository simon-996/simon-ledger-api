package com.simon.ledger.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.LedgerRoles;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.common.exception.VersionConflictException;
import com.simon.ledger.dto.req.MemberRoleUpdateReq;
import com.simon.ledger.dto.req.TransferOwnershipReq;
import com.simon.ledger.dto.req.VersionDeleteReq;
import com.simon.ledger.dto.resp.ConflictResp;
import com.simon.ledger.dto.resp.MemberResp;
import com.simon.ledger.dto.resp.VersionMutationResp;
import com.simon.ledger.entity.Ledger;
import com.simon.ledger.entity.LedgerInvite;
import com.simon.ledger.entity.LedgerMember;
import com.simon.ledger.entity.UserAccount;
import com.simon.ledger.mapper.LedgerInviteMapper;
import com.simon.ledger.mapper.LedgerMapper;
import com.simon.ledger.mapper.LedgerMemberMapper;
import com.simon.ledger.mapper.UserAccountMapper;
import com.simon.ledger.service.ChangeLogService;
import com.simon.ledger.service.MemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MemberServiceImpl extends ServiceImpl<LedgerMemberMapper, LedgerMember> implements MemberService {

    private static final int MEMBER_STATUS_ACTIVE = 1;

    private final LedgerMapper ledgerMapper;
    private final LedgerInviteMapper ledgerInviteMapper;
    private final UserAccountMapper userAccountMapper;
    private final ChangeLogService changeLogService;

    @Override
    public List<MemberResp> list(String ledgerUuid) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireLedger(ledgerUuid);
        requireActiveMember(ledger.getId(), userId);
        List<LedgerMember> members = baseMapper.selectList(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledger.getId())
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .orderByAsc(LedgerMember::getJoinedAt));
        Map<Long, UserAccount> userMap = userMap(members);
        return members.stream().map(member -> toResp(member, userMap.get(member.getUserId()))).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MemberResp updateRole(String ledgerUuid, String memberUuid, MemberRoleUpdateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        requireManageMemberPermission(operator);
        LedgerMember target = requireMemberForMutation(ledger.getId(), memberUuid);
        String newRole = normalizeRole(req.getRole());
        if (!LedgerRoles.isValidJoinableRole(newRole)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "角色不正确");
        }
        requireAssignRolePermission(operator.getRole(), target.getRole(), newRole);
        if (target.getDeletedAt() != null
                || !Integer.valueOf(MEMBER_STATUS_ACTIVE).equals(target.getStatus())
                || !target.getVersion().equals(req.getVersion())) {
            throw memberConflict(target, req.getVersion());
        }

        LocalDateTime updatedAt = LocalDateTime.now();
        int nextVersion = req.getVersion() + 1;
        int affected = baseMapper.update(null, Wrappers.<LedgerMember>lambdaUpdate()
                .eq(LedgerMember::getId, target.getId())
                .eq(LedgerMember::getVersion, req.getVersion())
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .set(LedgerMember::getRole, newRole)
                .set(LedgerMember::getVersion, nextVersion)
                .set(LedgerMember::getUpdatedAt, updatedAt));
        if (affected == 0) {
            LedgerMember latest = reloadMemberForUpdate(target.getId(), memberUuid);
            requireAssignRolePermission(operator.getRole(), latest.getRole(), newRole);
            throw memberConflict(latest, req.getVersion());
        }
        target.setRole(newRole);
        target.setVersion(nextVersion);
        target.setUpdatedAt(updatedAt);
        changeLogService.record(ledger.getId(), "member", target.getUuid(), "update", userId);
        return toResp(target, userAccountMapper.selectById(target.getUserId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public VersionMutationResp remove(String ledgerUuid, String memberUuid, VersionDeleteReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        requireManageMemberPermission(operator);
        LedgerMember target = requireMemberForMutation(ledger.getId(), memberUuid);
        requireRemoveRolePermission(operator.getRole(), target.getRole());
        if (target.getDeletedAt() != null
                || !Integer.valueOf(MEMBER_STATUS_ACTIVE).equals(target.getStatus())
                || !target.getVersion().equals(req.getVersion())) {
            throw memberConflict(target, req.getVersion());
        }

        LocalDateTime updatedAt = LocalDateTime.now();
        int nextVersion = req.getVersion() + 1;
        int affected = baseMapper.update(null, Wrappers.<LedgerMember>lambdaUpdate()
                .eq(LedgerMember::getId, target.getId())
                .eq(LedgerMember::getVersion, req.getVersion())
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .set(LedgerMember::getDeletedAt, updatedAt)
                .set(LedgerMember::getUpdatedAt, updatedAt)
                .set(LedgerMember::getVersion, nextVersion));
        if (affected == 0) {
            LedgerMember latest = reloadMemberForUpdate(target.getId(), memberUuid);
            requireRemoveRolePermission(operator.getRole(), latest.getRole());
            throw memberConflict(latest, req.getVersion());
        }
        target.setDeletedAt(updatedAt);
        target.setUpdatedAt(updatedAt);
        target.setVersion(nextVersion);
        disableUsableInvites(ledger.getId(), updatedAt);
        changeLogService.record(ledger.getId(), "member", target.getUuid(), "delete", userId);
        return new VersionMutationResp(target.getUuid(), nextVersion, true);
    }

    private void disableUsableInvites(Long ledgerId, LocalDateTime now) {
        ledgerInviteMapper.update(null, Wrappers.<LedgerInvite>lambdaUpdate()
                .eq(LedgerInvite::getLedgerId, ledgerId)
                .isNull(LedgerInvite::getDisabledAt)
                .gt(LedgerInvite::getExpiresAt, now)
                .apply("(max_uses IS NULL OR used_count < max_uses)")
                .set(LedgerInvite::getDisabledAt, now));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MemberResp transferOwnership(String ledgerUuid, TransferOwnershipReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        if (!LedgerRoles.OWNER.equals(operator.getRole())
                || !userId.equals(ledger.getOwnerUserId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        LedgerMember target = requireMemberForMutation(ledger.getId(), req.getTargetMemberUuid());
        if (target.getId().equals(operator.getId())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不能转让给自己");
        }
        if (target.getDeletedAt() != null
                || !Integer.valueOf(MEMBER_STATUS_ACTIVE).equals(target.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "目标成员已不在账本中");
        }
        UserAccount targetUser = userAccountMapper.selectById(target.getUserId());
        if (targetUser == null || targetUser.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "目标成员账号不可用");
        }
        if (!ledger.getVersion().equals(req.getVersion())) {
            throw new BusinessException(ErrorCode.CONFLICT, "账本版本已变化，请刷新后重试");
        }

        LocalDateTime updatedAt = LocalDateTime.now();
        int ledgerVersion = ledger.getVersion() + 1;
        int affected = ledgerMapper.update(null, Wrappers.<Ledger>lambdaUpdate()
                .eq(Ledger::getId, ledger.getId())
                .eq(Ledger::getVersion, ledger.getVersion())
                .isNull(Ledger::getDeletedAt)
                .set(Ledger::getOwnerUserId, target.getUserId())
                .set(Ledger::getVersion, ledgerVersion)
                .set(Ledger::getUpdatedAt, updatedAt));
        if (affected != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "账本版本已变化，请刷新后重试");
        }
        ledger.setOwnerUserId(target.getUserId());
        ledger.setVersion(ledgerVersion);
        ledger.setUpdatedAt(updatedAt);

        int operatorVersion = operator.getVersion() + 1;
        int targetVersion = target.getVersion() + 1;
        updateMemberRole(operator, LedgerRoles.ADMIN, operatorVersion, updatedAt);
        updateMemberRole(target, LedgerRoles.OWNER, targetVersion, updatedAt);
        changeLogService.record(ledger.getId(), "member", operator.getUuid(), "update", userId);
        changeLogService.record(ledger.getId(), "member", target.getUuid(), "update", userId);
        changeLogService.record(ledger.getId(), "ledger", ledger.getUuid(), "transfer", userId);
        return toResp(target, targetUser);
    }

    private void updateMemberRole(LedgerMember member, String role, int version, LocalDateTime updatedAt) {
        int affected = baseMapper.update(null, Wrappers.<LedgerMember>lambdaUpdate()
                .eq(LedgerMember::getId, member.getId())
                .eq(LedgerMember::getVersion, member.getVersion())
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .set(LedgerMember::getRole, role)
                .set(LedgerMember::getVersion, version)
                .set(LedgerMember::getUpdatedAt, updatedAt));
        if (affected != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "成员状态已变化，请刷新后重试");
        }
        member.setRole(role);
        member.setVersion(version);
        member.setUpdatedAt(updatedAt);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MemberResp restore(String ledgerUuid, String memberUuid, MemberRoleUpdateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        requireManageMemberPermission(operator);
        LedgerMember target = requireMemberForMutation(ledger.getId(), memberUuid);
        String newRole = normalizeRole(req.getRole());
        if (!LedgerRoles.isValidJoinableRole(newRole)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "角色不正确");
        }
        requireAssignRolePermission(operator.getRole(), target.getRole(), newRole);
        if (target.getDeletedAt() == null
                || !Integer.valueOf(MEMBER_STATUS_ACTIVE).equals(target.getStatus())
                || !target.getVersion().equals(req.getVersion())) {
            throw memberConflict(target, req.getVersion());
        }

        LocalDateTime updatedAt = LocalDateTime.now();
        int nextVersion = req.getVersion() + 1;
        int affected = baseMapper.update(null, Wrappers.<LedgerMember>lambdaUpdate()
                .eq(LedgerMember::getId, target.getId())
                .eq(LedgerMember::getVersion, req.getVersion())
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNotNull(LedgerMember::getDeletedAt)
                .set(LedgerMember::getRole, newRole)
                .set(LedgerMember::getDeletedAt, null)
                .set(LedgerMember::getUpdatedAt, updatedAt)
                .set(LedgerMember::getVersion, nextVersion));
        if (affected == 0) {
            LedgerMember latest = reloadMemberForUpdate(target.getId(), memberUuid);
            requireAssignRolePermission(operator.getRole(), latest.getRole(), newRole);
            throw memberConflict(latest, req.getVersion());
        }
        target.setRole(newRole);
        target.setDeletedAt(null);
        target.setUpdatedAt(updatedAt);
        target.setVersion(nextVersion);
        changeLogService.record(ledger.getId(), "member", target.getUuid(), "update", userId);
        return toResp(target, userAccountMapper.selectById(target.getUserId()));
    }

    private Ledger requireLedger(String ledgerUuid) {
        Ledger ledger = ledgerMapper.selectOne(Wrappers.<Ledger>lambdaQuery()
                .eq(Ledger::getUuid, ledgerUuid)
                .isNull(Ledger::getDeletedAt));
        if (ledger == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "账本不存在");
        }
        return ledger;
    }

    private Ledger requireActiveLedgerForMutation(String ledgerUuid) {
        Ledger ledger = ledgerMapper.selectOne(Wrappers.<Ledger>lambdaQuery()
                .eq(Ledger::getUuid, ledgerUuid)
                .isNull(Ledger::getDeletedAt)
                .last("FOR UPDATE"));
        if (ledger == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "账本不存在");
        }
        return ledger;
    }

    private LedgerMember requireActiveMember(Long ledgerId, Long userId) {
        LedgerMember member = baseMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledgerId)
                .eq(LedgerMember::getUserId, userId)
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt));
        if (member == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return member;
    }

    private LedgerMember requireMemberForMutation(Long ledgerId, String memberUuid) {
        LedgerMember member = baseMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledgerId)
                .eq(LedgerMember::getUuid, memberUuid)
                .last("FOR UPDATE"));
        if (member == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "成员不存在");
        }
        return member;
    }

    private LedgerMember requireActiveMemberForUpdate(Long ledgerId, Long userId) {
        LedgerMember member = baseMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledgerId)
                .eq(LedgerMember::getUserId, userId)
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .last("FOR UPDATE"));
        if (member == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return member;
    }

    private LedgerMember reloadMemberForUpdate(Long memberId, String memberUuid) {
        LedgerMember latest = baseMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getId, memberId)
                .last("FOR UPDATE"));
        if (latest == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "成员不存在: " + memberUuid);
        }
        return latest;
    }

    private void requireManageMemberPermission(LedgerMember member) {
        if (!LedgerRoles.canManageLedger(member.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private void requireAssignRolePermission(String operatorRole, String targetRole, String newRole) {
        if (LedgerRoles.canAssignRole(operatorRole, targetRole, newRole)) {
            return;
        }
        if (LedgerRoles.isOwner(targetRole)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "不能修改 owner 角色");
        }
        if (LedgerRoles.ADMIN.equals(targetRole) || LedgerRoles.ADMIN.equals(newRole)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有 owner 可以管理 admin");
        }
        throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    private void requireRemoveRolePermission(String operatorRole, String targetRole) {
        if (LedgerRoles.canRemoveRole(operatorRole, targetRole)) {
            return;
        }
        if (LedgerRoles.isOwner(targetRole)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "不能移除 owner");
        }
        if (LedgerRoles.ADMIN.equals(targetRole)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只有 owner 可以移除 admin");
        }
        throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    private Map<Long, UserAccount> userMap(List<LedgerMember> members) {
        List<Long> userIds = members.stream().map(LedgerMember::getUserId).distinct().toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userAccountMapper.selectList(Wrappers.<UserAccount>lambdaQuery().in(UserAccount::getId, userIds))
                .stream()
                .collect(Collectors.toMap(UserAccount::getId, Function.identity(), (a, b) -> a));
    }

    private MemberResp toResp(LedgerMember member, UserAccount user) {
        MemberResp resp = new MemberResp();
        resp.setUuid(member.getUuid());
        resp.setUserUuid(user == null ? null : user.getUuid());
        resp.setNickname(user == null ? null : user.getNickname());
        resp.setAvatar(user == null ? null : user.getAvatar());
        resp.setRole(member.getRole());
        resp.setStatus(member.getStatus());
        resp.setVersion(member.getVersion());
        resp.setJoinedAt(member.getJoinedAt());
        return resp;
    }

    private VersionConflictException memberConflict(LedgerMember member, Integer submittedVersion) {
        MemberResp snapshot = toResp(member, userAccountMapper.selectById(member.getUserId()));
        return new VersionConflictException(new ConflictResp(
                "member",
                member.getUuid(),
                submittedVersion,
                member.getVersion(),
                member.getDeletedAt() != null,
                snapshot
        ));
    }

    private String normalizeRole(String role) {
        return role == null ? "" : role.trim().toLowerCase();
    }
}
