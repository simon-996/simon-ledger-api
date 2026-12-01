package com.simon.ledger.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.LedgerRoles;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.common.exception.VersionConflictException;
import com.simon.ledger.dto.req.InviteCreateReq;
import com.simon.ledger.dto.req.InviteJoinReq;
import com.simon.ledger.dto.req.InviteRegenerateReq;
import com.simon.ledger.dto.resp.InviteClaimablePersonResp;
import com.simon.ledger.dto.resp.ConflictResp;
import com.simon.ledger.dto.resp.InviteMemberSummaryResp;
import com.simon.ledger.dto.resp.InviteJoinResp;
import com.simon.ledger.dto.resp.InviteResp;
import com.simon.ledger.dto.resp.LedgerMemberSummaryResp;
import com.simon.ledger.dto.resp.LedgerResp;
import com.simon.ledger.dto.resp.MemberResp;
import com.simon.ledger.dto.resp.PersonResp;
import com.simon.ledger.entity.Ledger;
import com.simon.ledger.entity.LedgerInvite;
import com.simon.ledger.entity.LedgerMember;
import com.simon.ledger.entity.LedgerPerson;
import com.simon.ledger.entity.UserAccount;
import com.simon.ledger.mapper.LedgerInviteMapper;
import com.simon.ledger.mapper.LedgerMapper;
import com.simon.ledger.mapper.LedgerMemberMapper;
import com.simon.ledger.mapper.LedgerPersonMapper;
import com.simon.ledger.mapper.UserAccountMapper;
import com.simon.ledger.service.ChangeLogService;
import com.simon.ledger.service.InviteService;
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
public class InviteServiceImpl extends ServiceImpl<LedgerInviteMapper, LedgerInvite> implements InviteService {

    private static final int MEMBER_STATUS_ACTIVE = 1;
    private static final List<Integer> ALLOWED_REGENERATE_DAYS = List.of(1, 3, 5, 7);

    private final LedgerMapper ledgerMapper;
    private final LedgerMemberMapper ledgerMemberMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private LedgerPersonMapper ledgerPersonMapper;
    private final UserAccountMapper userAccountMapper;
    private final ChangeLogService changeLogService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InviteResp create(String ledgerUuid, InviteCreateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        String role = normalizeRole(req.getRole());
        if (!LedgerRoles.isValidJoinableRole(role)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请角色不正确");
        }
        requireInvitePermission(operator, role);
        LocalDateTime now = LocalDateTime.now();
        disableUsableInvites(ledger.getId(), now);
        LedgerInvite invite = createInvite(ledger, userId, role, req.getMaxUses(), req.getExpiresAt(), now);
        return toResp(invite, ledger);
    }

    @Override
    public InviteResp current(String ledgerUuid) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireLedger(ledgerUuid);
        requireLedgerManager(ledger.getId(), userId);
        LedgerInvite invite = currentUsableInvite(ledger.getId(), LocalDateTime.now());
        return invite == null ? null : toResp(invite, ledger);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InviteResp regenerate(String ledgerUuid, InviteRegenerateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        int days = requireAllowedDays(req.getDays());
        String role = normalizeRole(req.getRole());
        if (!LedgerRoles.isValidJoinableRole(role)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请角色不正确");
        }
        requireInvitePermission(operator, role);
        LocalDateTime now = LocalDateTime.now();
        disableUsableInvites(ledger.getId(), now);
        LedgerInvite invite = createInvite(ledger, userId, role, req.getMaxUses(), now.plusDays(days), now);
        return toResp(invite, ledger);
    }

    private LedgerInvite createInvite(
            Ledger ledger,
            Long userId,
            String role,
            Integer maxUses,
            LocalDateTime expiresAt,
            LocalDateTime now
    ) {
        LedgerInvite invite = new LedgerInvite();
        invite.setUuid(IdUtil.fastSimpleUUID());
        invite.setLedgerId(ledger.getId());
        invite.setCode(generateCode());
        invite.setRole(role);
        invite.setCreatedByUserId(userId);
        invite.setMaxUses(maxUses);
        invite.setUsedCount(0);
        invite.setExpiresAt(expiresAt);
        invite.setCreatedAt(now);
        save(invite);
        return invite;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revoke(String ledgerUuid, String inviteUuid) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember operator = requireActiveMemberForUpdate(ledger.getId(), userId);
        if (!LedgerRoles.canManageLedger(operator.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        LedgerInvite invite = baseMapper.selectOne(Wrappers.<LedgerInvite>lambdaQuery()
                .eq(LedgerInvite::getLedgerId, ledger.getId())
                .eq(LedgerInvite::getUuid, inviteUuid)
                .last("FOR UPDATE"));
        if (invite == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "邀请码不存在");
        }
        if (invite.getDisabledAt() != null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        int affected = baseMapper.update(null, Wrappers.<LedgerInvite>lambdaUpdate()
                .eq(LedgerInvite::getId, invite.getId())
                .isNull(LedgerInvite::getDisabledAt)
                .set(LedgerInvite::getDisabledAt, now));
        if (affected != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "邀请码状态已变化，请刷新后重试");
        }
        changeLogService.record(ledger.getId(), "invite", invite.getUuid(), "delete", userId);
    }

    @Override
    public InviteResp getByCode(String code) {
        LedgerInvite invite = requireInvite(code);
        Ledger ledger = ledgerMapper.selectById(invite.getLedgerId());
        if (ledger == null || ledger.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "账本不存在");
        }
        if (isUnusable(invite)) {
            return toRestrictedResp(invite);
        }
        InviteResp resp = toResp(invite, ledger);
        if (isLoggedIn()) {
            resp.setClaimablePeople(claimablePeople(ledger.getId(), StpUtil.getLoginIdAsLong()));
        }
        return resp;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InviteJoinResp join(String code, InviteJoinReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        LedgerInvite located = requireInvite(code);
        Ledger ledger = requireActiveLedgerForMutation(located.getLedgerId());
        LedgerInvite invite = requireUsableInviteForUpdate(located.getId(), code);
        String invitedRole = normalizeRole(invite.getRole());
        if (!LedgerRoles.isValidJoinableRole(invitedRole)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请角色不正确");
        }
        if (LedgerRoles.ADMIN.equals(invitedRole)) {
            requireAdminInviteCreatedByCurrentOwner(ledger.getId(), invite.getCreatedByUserId());
        }

        LedgerMember exists = ledgerMemberMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledger.getId())
                .eq(LedgerMember::getUserId, userId)
                .last("FOR UPDATE"));
        boolean admission = exists == null || exists.getDeletedAt() != null
                || !Integer.valueOf(MEMBER_STATUS_ACTIVE).equals(exists.getStatus());
        if (admission) {
            ensureInviteCapacity(invite);
        }
        UserAccount user = requireCurrentAccountForJoin(userId);
        String claimPersonUuid = req == null ? null : req.getClaimPersonUuid();
        LedgerPerson claimedPerson = null;
        if (claimPersonUuid != null && !claimPersonUuid.isBlank()) {
            claimedPerson = claimUnlinkedPerson(ledger, user, claimPersonUuid, userId);
        }
        LedgerMember member;
        if (exists == null) {
            member = new LedgerMember();
            member.setUuid(IdUtil.fastSimpleUUID());
            member.setLedgerId(ledger.getId());
            member.setUserId(userId);
            member.setRole(invitedRole);
            member.setStatus(MEMBER_STATUS_ACTIVE);
            member.setJoinedAt(LocalDateTime.now());
            if (ledgerMemberMapper.insert(member) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT, "加入账本失败，请重试");
            }
            changeLogService.record(ledger.getId(), "member", member.getUuid(), "create", userId);
        } else {
            if (admission) {
                restoreExistingMember(ledger, exists, invitedRole, userId);
            }
            member = exists;
        }
        LedgerPerson person = claimedPerson == null
                ? ensureLinkedPerson(ledger, user, userId)
                : claimedPerson;
        if (admission) {
            incrementInviteUsage(invite);
        }
        return toJoinResp(invite, ledger, member, user, person);
    }

    private UserAccount requireCurrentAccountForJoin(Long userId) {
        UserAccount user = userAccountMapper.selectOne(Wrappers.<UserAccount>lambdaQuery()
                .eq(UserAccount::getId, userId)
                .eq(UserAccount::getStatus, 1)
                .isNull(UserAccount::getDeletedAt)
                .last("FOR UPDATE"));
        if (user == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "账号不可用");
        }
        return user;
    }

    private void ensureInviteCapacity(LedgerInvite invite) {
        if (invite.getMaxUses() != null && invite.getUsedCount() >= invite.getMaxUses()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请码使用次数已达上限");
        }
    }

    private boolean isLoggedIn() {
        try {
            return StpUtil.isLogin();
        } catch (Exception ignored) {
            return false;
        }
    }

    private List<InviteClaimablePersonResp> claimablePeople(Long ledgerId, Long userId) {
        List<LedgerPerson> people = ledgerPersonMapper.selectList(
                Wrappers.<LedgerPerson>lambdaQuery()
                        .eq(LedgerPerson::getLedgerId, ledgerId)
                        .isNull(LedgerPerson::getLinkedUserId)
                        .isNull(LedgerPerson::getDeletedAt)
                        .orderByAsc(LedgerPerson::getName)
                        .orderByAsc(LedgerPerson::getId));
        return people.stream().map(person -> {
            InviteClaimablePersonResp resp = new InviteClaimablePersonResp();
            resp.setUuid(person.getUuid());
            resp.setName(person.getName());
            resp.setAvatar(person.getAvatar());
            return resp;
        }).toList();
    }

    private LedgerPerson claimUnlinkedPerson(
            Ledger ledger,
            UserAccount user,
            String personUuid,
            Long operatorId
    ) {
        List<LedgerPerson> linked = ledgerPersonMapper.selectList(
                Wrappers.<LedgerPerson>lambdaQuery()
                        .eq(LedgerPerson::getLedgerId, ledger.getId())
                        .eq(LedgerPerson::getLinkedUserId, user.getId())
                        .isNull(LedgerPerson::getDeletedAt)
                        .last("FOR UPDATE"));
        if (!linked.isEmpty()) {
            if (linked.get(0).getUuid().equals(personUuid)) {
                return linked.get(0);
            }
            throw new BusinessException(ErrorCode.CONFLICT, "你已绑定账本中的其他参与人");
        }
        LedgerPerson person = ledgerPersonMapper.selectOne(
                Wrappers.<LedgerPerson>lambdaQuery()
                        .eq(LedgerPerson::getLedgerId, ledger.getId())
                        .eq(LedgerPerson::getUuid, personUuid)
                        .last("FOR UPDATE"));
        if (person == null || person.getDeletedAt() != null || person.getLinkedUserId() != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "该参与人已被其他成员认领，请换一个");
        }
        int nextVersion = person.getVersion() + 1;
        int affected = ledgerPersonMapper.update(null,
                Wrappers.<LedgerPerson>lambdaUpdate()
                        .eq(LedgerPerson::getId, person.getId())
                        .eq(LedgerPerson::getVersion, person.getVersion())
                        .isNull(LedgerPerson::getLinkedUserId)
                        .isNull(LedgerPerson::getDeletedAt)
                        .set(LedgerPerson::getLinkedUserId, user.getId())
                        .set(LedgerPerson::getAvatar,
                                com.simon.ledger.common.InputValues.avatar(user.getAvatar()))
                        .set(LedgerPerson::getUpdatedAt, LocalDateTime.now())
                        .set(LedgerPerson::getVersion, nextVersion));
        if (affected != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "该参与人已被其他成员认领，请换一个");
        }
        person.setLinkedUserId(user.getId());
        person.setAvatar(com.simon.ledger.common.InputValues.avatar(user.getAvatar()));
        person.setVersion(nextVersion);
        changeLogService.record(ledger.getId(), "person", person.getUuid(), "claim", operatorId);
        return person;
    }

    private LedgerPerson ensureLinkedPerson(Ledger ledger, UserAccount user, Long operatorId) {
        List<LedgerPerson> candidates = ledgerPersonMapper.selectList(
                Wrappers.<LedgerPerson>lambdaQuery()
                        .eq(LedgerPerson::getLedgerId, ledger.getId())
                        .eq(LedgerPerson::getLinkedUserId, user.getId())
                        .orderByAsc(LedgerPerson::getId)
                        .last("FOR UPDATE"));
        LedgerPerson person = candidates.stream()
                .filter(item -> item.getDeletedAt() == null)
                .findFirst()
                .orElseGet(() -> candidates.stream().findFirst().orElse(null));
        LocalDateTime now = LocalDateTime.now();
        if (person == null) {
            person = new LedgerPerson();
            person.setUuid(IdUtil.fastSimpleUUID());
            person.setLedgerId(ledger.getId());
            person.setLinkedUserId(user.getId());
            person.setName(user.getNickname());
            person.setAvatar(com.simon.ledger.common.InputValues.avatar(user.getAvatar()));
            person.setVersion(1);
            if (ledgerPersonMapper.insert(person) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT, "创建参与人失败，请重试");
            }
            changeLogService.record(ledger.getId(), "person", person.getUuid(), "create", operatorId);
            return person;
        }
        boolean changed = !java.util.Objects.equals(person.getName(), user.getNickname())
                || !java.util.Objects.equals(person.getAvatar(), com.simon.ledger.common.InputValues.avatar(user.getAvatar()))
                || person.getDeletedAt() != null;
        if (!changed) {
            return person;
        }
        Integer observedVersion = person.getVersion();
        int nextVersion = observedVersion + 1;
        LambdaUpdateWrapper<LedgerPerson> update = Wrappers.<LedgerPerson>lambdaUpdate()
                .eq(LedgerPerson::getId, person.getId())
                .eq(LedgerPerson::getVersion, observedVersion)
                .set(LedgerPerson::getName, user.getNickname())
                .set(LedgerPerson::getAvatar, com.simon.ledger.common.InputValues.avatar(user.getAvatar()))
                .set(LedgerPerson::getUpdatedAt, now)
                .set(LedgerPerson::getVersion, nextVersion);
        if (person.getDeletedAt() != null) {
            update.isNotNull(LedgerPerson::getDeletedAt)
                    .set(LedgerPerson::getDeletedAt, null);
        } else {
            update.isNull(LedgerPerson::getDeletedAt);
        }
        if (ledgerPersonMapper.update(null, update) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "参与人状态已变化，请重试");
        }
        person.setName(user.getNickname());
        person.setAvatar(com.simon.ledger.common.InputValues.avatar(user.getAvatar()));
        person.setDeletedAt(null);
        person.setUpdatedAt(now);
        person.setVersion(nextVersion);
        changeLogService.record(ledger.getId(), "person", person.getUuid(), "update", operatorId);
        return person;
    }

    private InviteJoinResp toJoinResp(
            LedgerInvite invite,
            Ledger ledger,
            LedgerMember member,
            UserAccount user,
            LedgerPerson person
    ) {
        InviteResp inviteResp = toResp(invite, ledger);
        MemberResp memberResp = toMemberResp(member, user);
        PersonResp personResp = new PersonResp();
        personResp.setUuid(person.getUuid());
        personResp.setLedgerUuid(ledger.getUuid());
        personResp.setLinkedUserUuid(user.getUuid());
        personResp.setName(person.getName());
        personResp.setAvatar(person.getAvatar());
        personResp.setVersion(person.getVersion());
        personResp.setCreatedAt(person.getCreatedAt());
        personResp.setUpdatedAt(person.getUpdatedAt());

        LedgerResp ledgerResp = new LedgerResp();
        ledgerResp.setUuid(ledger.getUuid());
        ledgerResp.setName(ledger.getName());
        ledgerResp.setBaseCurrencyCode(ledger.getBaseCurrencyCode());
        ledgerResp.setExchangeRateToCny(com.simon.ledger.common.CurrencyRates.baseRateToCny(ledger));
        ledgerResp.setCurrencyRatesToCny(com.simon.ledger.common.CurrencyRates.effective(ledger));
        ledgerResp.setVersion(ledger.getVersion());
        ledgerResp.setRole(member.getRole());
        List<LedgerMember> activeMembers = ledgerMemberMapper.selectList(
                Wrappers.<LedgerMember>lambdaQuery()
                        .eq(LedgerMember::getLedgerId, ledger.getId())
                        .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                        .isNull(LedgerMember::getDeletedAt)
                        .orderByAsc(LedgerMember::getJoinedAt));
        ledgerResp.setMemberCount(activeMembers.size());
        Map<Long, UserAccount> users = userMap(activeMembers);
        ledgerResp.setMembers(activeMembers.stream().map(item -> {
            LedgerMemberSummaryResp summary = new LedgerMemberSummaryResp();
            UserAccount linked = users.get(item.getUserId());
            summary.setUuid(item.getUuid());
            summary.setUserUuid(linked == null ? null : linked.getUuid());
            summary.setNickname(linked == null ? null : linked.getNickname());
            summary.setAvatar(linked == null ? null : linked.getAvatar());
            summary.setRole(item.getRole());
            summary.setVersion(item.getVersion());
            return summary;
        }).toList());
        ledgerResp.setCreatedAt(ledger.getCreatedAt());
        ledgerResp.setUpdatedAt(ledger.getUpdatedAt());

        InviteJoinResp response = new InviteJoinResp();
        org.springframework.beans.BeanUtils.copyProperties(inviteResp, response);
        response.setInvite(inviteResp);
        response.setLedger(ledgerResp);
        response.setMember(memberResp);
        response.setPerson(personResp);
        return response;
    }

    private void restoreExistingMember(Ledger ledger, LedgerMember observed, String invitedRole, Long userId) {
        Integer observedVersion = observed.getVersion();
        int nextVersion = observedVersion + 1;
        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<LedgerMember> wrapper = Wrappers.<LedgerMember>lambdaUpdate()
                .eq(LedgerMember::getId, observed.getId())
                .eq(LedgerMember::getVersion, observedVersion)
                .and(condition -> condition
                        .ne(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                        .or()
                        .isNotNull(LedgerMember::getDeletedAt))
                .set(LedgerMember::getRole, invitedRole)
                .set(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .set(LedgerMember::getJoinedAt, now)
                .set(LedgerMember::getDeletedAt, null)
                .set(LedgerMember::getUpdatedAt, now)
                .set(LedgerMember::getVersion, nextVersion);
        if (ledgerMemberMapper.update(null, wrapper) != 1) {
            LedgerMember latest = ledgerMemberMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                    .eq(LedgerMember::getId, observed.getId())
                    .last("FOR UPDATE"));
            throw memberConflict(observed, latest, observedVersion);
        }

        observed.setRole(invitedRole);
        observed.setStatus(MEMBER_STATUS_ACTIVE);
        observed.setJoinedAt(now);
        observed.setDeletedAt(null);
        observed.setUpdatedAt(now);
        observed.setVersion(nextVersion);
        changeLogService.record(ledger.getId(), "member", observed.getUuid(), "update", userId);
    }

    private VersionConflictException memberConflict(
            LedgerMember observed,
            LedgerMember latest,
            Integer submittedVersion
    ) {
        if (latest == null) {
            return new VersionConflictException(new ConflictResp(
                    "member",
                    observed.getUuid(),
                    submittedVersion,
                    null,
                    true,
                    null
            ));
        }
        UserAccount user = userAccountMapper.selectById(latest.getUserId());
        return new VersionConflictException(new ConflictResp(
                "member",
                latest.getUuid(),
                submittedVersion,
                latest.getVersion(),
                latest.getDeletedAt() != null,
                toMemberResp(latest, user)
        ));
    }

    private MemberResp toMemberResp(LedgerMember member, UserAccount user) {
        MemberResp resp = new MemberResp();
        resp.setUuid(member.getUuid());
        resp.setUserUuid(user == null ? null : user.getUuid());
        resp.setNickname(user == null ? null : user.getNickname());
        resp.setAvatar(user == null ? null : com.simon.ledger.common.InputValues.avatar(user.getAvatar()));
        resp.setRole(member.getRole());
        resp.setStatus(member.getStatus());
        resp.setJoinedAt(member.getJoinedAt());
        resp.setVersion(member.getVersion());
        return resp;
    }

    private void incrementInviteUsage(LedgerInvite invite) {
        int oldUsedCount = invite.getUsedCount();
        LambdaUpdateWrapper<LedgerInvite> wrapper = Wrappers.<LedgerInvite>lambdaUpdate()
                .eq(LedgerInvite::getId, invite.getId())
                .isNull(LedgerInvite::getDisabledAt)
                .gt(LedgerInvite::getExpiresAt, LocalDateTime.now())
                .apply("(max_uses IS NULL OR used_count < max_uses)")
                .setSql("used_count = used_count + 1");
        if (baseMapper.update(null, wrapper) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "邀请码状态已变化，请重试");
        }
        invite.setUsedCount(oldUsedCount + 1);
    }

    private LedgerInvite currentUsableInvite(Long ledgerId, LocalDateTime now) {
        return getOne(Wrappers.<LedgerInvite>lambdaQuery()
                .eq(LedgerInvite::getLedgerId, ledgerId)
                .isNull(LedgerInvite::getDisabledAt)
                .gt(LedgerInvite::getExpiresAt, now)
                .apply("(max_uses IS NULL OR used_count < max_uses)")
                .orderByDesc(LedgerInvite::getCreatedAt)
                .orderByDesc(LedgerInvite::getId)
                .last("limit 1"));
    }

    private void disableUsableInvites(Long ledgerId, LocalDateTime now) {
        LambdaUpdateWrapper<LedgerInvite> wrapper = Wrappers.<LedgerInvite>lambdaUpdate()
                .eq(LedgerInvite::getLedgerId, ledgerId)
                .isNull(LedgerInvite::getDisabledAt)
                .gt(LedgerInvite::getExpiresAt, now)
                .apply("(max_uses IS NULL OR used_count < max_uses)")
                .set(LedgerInvite::getDisabledAt, now);
        baseMapper.update(null, wrapper);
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

    private Ledger requireActiveLedgerForMutation(Long ledgerId) {
        Ledger ledger = ledgerMapper.selectOne(Wrappers.<Ledger>lambdaQuery()
                .eq(Ledger::getId, ledgerId)
                .isNull(Ledger::getDeletedAt)
                .last("FOR UPDATE"));
        if (ledger == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "账本不存在");
        }
        return ledger;
    }

    private LedgerMember requireActiveMember(Long ledgerId, Long userId) {
        LedgerMember member = ledgerMemberMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledgerId)
                .eq(LedgerMember::getUserId, userId)
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt));
        if (member == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return member;
    }

    private LedgerMember requireActiveMemberForUpdate(Long ledgerId, Long userId) {
        LedgerMember member = ledgerMemberMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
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

    private void requireInvitePermission(LedgerMember operator, String invitedRole) {
        if (!LedgerRoles.canCreateInvite(operator.getRole(), invitedRole)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private void requireAdminInviteCreatedByCurrentOwner(Long ledgerId, Long createdByUserId) {
        if (createdByUserId == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        LedgerMember creator = ledgerMemberMapper.selectOne(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledgerId)
                .eq(LedgerMember::getUserId, createdByUserId)
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .last("FOR UPDATE"));
        if (creator == null || !LedgerRoles.OWNER.equals(creator.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private void requireLedgerManager(Long ledgerId, Long userId) {
        LedgerMember member = requireActiveMember(ledgerId, userId);
        if (!LedgerRoles.canManageLedger(member.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private LedgerInvite requireInvite(String code) {
        LedgerInvite invite = baseMapper.selectOne(
                Wrappers.<LedgerInvite>lambdaQuery().eq(LedgerInvite::getCode, code));
        if (invite == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "邀请码不存在");
        }
        return invite;
    }

    private LedgerInvite requireUsableInviteForUpdate(Long inviteId, String code) {
        LedgerInvite invite = baseMapper.selectOne(Wrappers.<LedgerInvite>lambdaQuery()
                .eq(LedgerInvite::getId, inviteId)
                .eq(LedgerInvite::getCode, code)
                .last("FOR UPDATE"));
        if (invite == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "邀请码不存在");
        }
        if (invite.getDisabledAt() != null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请码已禁用");
        }
        if (!invite.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请码已过期");
        }
        return invite;
    }

    private boolean isUnusable(LedgerInvite invite) {
        boolean disabled = invite.getDisabledAt() != null;
        boolean expired = invite.getExpiresAt() == null
                || !invite.getExpiresAt().isAfter(LocalDateTime.now());
        Integer maxUses = invite.getMaxUses();
        Integer usedCount = invite.getUsedCount();
        boolean exhausted = maxUses != null
                && usedCount != null
                && usedCount >= maxUses;
        return disabled || expired || exhausted;
    }

    /**
     * Invalid invite previews must not disclose ledger names, members or rates
     * to an unauthenticated caller.
     */
    private InviteResp toRestrictedResp(LedgerInvite invite) {
        InviteResp resp = new InviteResp();
        resp.setCode(invite.getCode());
        resp.setLedgerUuid("");
        resp.setLedgerName("");
        resp.setLedgerBaseCurrencyCode("CNY");
        resp.setLedgerMemberCount(0);
        resp.setLedgerMembers(List.of());
        resp.setRole("");
        resp.setMaxUses(invite.getMaxUses());
        resp.setUsedCount(invite.getUsedCount());
        resp.setExpiresAt(invite.getExpiresAt());
        resp.setExpired(invite.getExpiresAt() == null
                || !invite.getExpiresAt().isAfter(LocalDateTime.now()));
        resp.setDisabled(invite.getDisabledAt() != null);
        return resp;
    }

    private InviteResp toResp(LedgerInvite invite, Ledger ledger) {
        List<LedgerMember> members = ledgerMemberMapper.selectList(Wrappers.<LedgerMember>lambdaQuery()
                .eq(LedgerMember::getLedgerId, ledger.getId())
                .eq(LedgerMember::getStatus, MEMBER_STATUS_ACTIVE)
                .isNull(LedgerMember::getDeletedAt)
                .orderByAsc(LedgerMember::getJoinedAt));
        Map<Long, UserAccount> userMap = userMap(members);

        InviteResp resp = new InviteResp();
        resp.setUuid(invite.getUuid());
        resp.setCode(invite.getCode());
        resp.setLedgerUuid(ledger.getUuid());
        resp.setLedgerName(ledger.getName());
        resp.setLedgerBaseCurrencyCode(ledger.getBaseCurrencyCode());
        resp.setLedgerExchangeRateToCny(com.simon.ledger.common.CurrencyRates.baseRateToCny(ledger));
        resp.setLedgerCurrencyRatesToCny(com.simon.ledger.common.CurrencyRates.effective(ledger));
        resp.setLedgerMemberCount(members.size());
        resp.setLedgerMembers(members.stream()
                .map(member -> toMemberSummary(member, userMap.get(member.getUserId())))
                .toList());
        resp.setRole(invite.getRole());
        resp.setMaxUses(invite.getMaxUses());
        resp.setUsedCount(invite.getUsedCount());
        resp.setExpiresAt(invite.getExpiresAt());
        resp.setCreatedAt(invite.getCreatedAt());
        resp.setExpired(!invite.getExpiresAt().isAfter(LocalDateTime.now()));
        resp.setDisabled(invite.getDisabledAt() != null);
        return resp;
    }

    private Map<Long, UserAccount> userMap(List<LedgerMember> members) {
        List<Long> userIds = members.stream()
                .map(LedgerMember::getUserId)
                .distinct()
                .toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userAccountMapper.selectList(Wrappers.<UserAccount>lambdaQuery().in(UserAccount::getId, userIds))
                .stream()
                .collect(Collectors.toMap(UserAccount::getId, Function.identity(), (a, b) -> a));
    }

    private InviteMemberSummaryResp toMemberSummary(LedgerMember member, UserAccount user) {
        InviteMemberSummaryResp resp = new InviteMemberSummaryResp();
        resp.setNickname(user == null ? null : user.getNickname());
        resp.setAvatar(user == null ? null : com.simon.ledger.common.InputValues.avatar(user.getAvatar()));
        resp.setRole(member.getRole());
        return resp;
    }

    private String generateCode() {
        String code;
        do {
            code = RandomUtil.randomStringUpper(8);
        } while (baseMapper.selectCount(
                Wrappers.<LedgerInvite>lambdaQuery().eq(LedgerInvite::getCode, code)) > 0);
        return code;
    }

    private String normalizeRole(String role) {
        return role == null ? "" : role.trim().toLowerCase();
    }

    private int requireAllowedDays(Integer days) {
        if (days == null || !ALLOWED_REGENERATE_DAYS.contains(days)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请有效期不正确");
        }
        return days;
    }
}
