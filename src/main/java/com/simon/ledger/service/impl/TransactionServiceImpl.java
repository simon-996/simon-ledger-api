package com.simon.ledger.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.simon.ledger.common.CurrencyRates;
import com.simon.ledger.common.ErrorCode;
import com.simon.ledger.common.LedgerRoles;
import com.simon.ledger.common.SettlementRules;
import com.simon.ledger.common.SplitRules;
import com.simon.ledger.common.TransactionDatePrecisions;
import com.simon.ledger.common.exception.BusinessException;
import com.simon.ledger.common.exception.VersionConflictException;
import com.simon.ledger.dto.req.TransactionCreateReq;
import com.simon.ledger.dto.req.TransactionListReq;
import com.simon.ledger.dto.req.TransactionUpdateReq;
import com.simon.ledger.dto.req.VersionDeleteReq;
import com.simon.ledger.dto.resp.ConflictResp;
import com.simon.ledger.dto.resp.PageResp;
import com.simon.ledger.dto.resp.TransactionResp;
import com.simon.ledger.dto.resp.TransactionShareResp;
import com.simon.ledger.dto.resp.VersionMutationResp;
import com.simon.ledger.entity.Ledger;
import com.simon.ledger.entity.LedgerMember;
import com.simon.ledger.entity.LedgerPerson;
import com.simon.ledger.entity.LedgerTransaction;
import com.simon.ledger.entity.LedgerTransactionPerson;
import com.simon.ledger.entity.UserAccount;
import com.simon.ledger.mapper.LedgerMapper;
import com.simon.ledger.mapper.LedgerMemberMapper;
import com.simon.ledger.mapper.LedgerPersonMapper;
import com.simon.ledger.mapper.LedgerTransactionMapper;
import com.simon.ledger.mapper.LedgerTransactionPersonMapper;
import com.simon.ledger.mapper.UserAccountMapper;
import com.simon.ledger.service.ChangeLogService;
import com.simon.ledger.service.TransactionService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class TransactionServiceImpl extends ServiceImpl<LedgerTransactionMapper, LedgerTransaction> implements TransactionService {

    private static final int MEMBER_STATUS_ACTIVE = 1;
    private static final int TYPE_EXPENSE = 0;
    private static final int TYPE_INCOME = 1;
    private static final int MAX_CREATE_ATTEMPTS = 3;
    // Old clients send a zoneless local timestamp. Accept the widest legal
    // travel timezone (UTC+14) so Tokyo/Sydney/Kiritimati entries are not
    // rejected as "future", while still blocking obviously wrong dates.
    private static final ZoneId MAX_CLIENT_ZONE = ZoneId.of("Pacific/Kiritimati");

    private final LedgerMapper ledgerMapper;
    private final LedgerMemberMapper ledgerMemberMapper;
    private final LedgerPersonMapper ledgerPersonMapper;
    private final LedgerTransactionPersonMapper ledgerTransactionPersonMapper;
    private final UserAccountMapper userAccountMapper;
    private final ChangeLogService changeLogService;
    private final TransactionTemplate createTransactions;

    public TransactionServiceImpl(
            LedgerMapper ledgerMapper,
            LedgerMemberMapper ledgerMemberMapper,
            LedgerPersonMapper ledgerPersonMapper,
            LedgerTransactionPersonMapper ledgerTransactionPersonMapper,
            UserAccountMapper userAccountMapper,
            ChangeLogService changeLogService,
            PlatformTransactionManager transactionManager
    ) {
        this.ledgerMapper = ledgerMapper;
        this.ledgerMemberMapper = ledgerMemberMapper;
        this.ledgerPersonMapper = ledgerPersonMapper;
        this.ledgerTransactionPersonMapper = ledgerTransactionPersonMapper;
        this.userAccountMapper = userAccountMapper;
        this.changeLogService = changeLogService;
        this.createTransactions = new TransactionTemplate(transactionManager);
        this.createTransactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.createTransactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public PageResp<TransactionResp> list(String ledgerUuid, TransactionListReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireLedger(ledgerUuid);
        requireActiveMember(ledger.getId(), userId);

        LambdaQueryWrapper<LedgerTransaction> wrapper = Wrappers.<LedgerTransaction>lambdaQuery()
                .eq(LedgerTransaction::getLedgerId, ledger.getId())
                .isNull(LedgerTransaction::getDeletedAt)
                .ge(req.getStartAt() != null, LedgerTransaction::getHappenedAt, req.getStartAt())
                .le(req.getEndAt() != null, LedgerTransaction::getHappenedAt, req.getEndAt())
                .eq(req.getType() != null, LedgerTransaction::getType, req.getType())
                .eq(StringUtils.hasText(req.getCategory()), LedgerTransaction::getCategory, normalize(req.getCategory()))
                .orderByDesc(LedgerTransaction::getHappenedAt)
                .orderByDesc(LedgerTransaction::getCreatedAt);

        if (StringUtils.hasText(req.getPersonUuid())) {
            LedgerPerson person = requirePerson(ledger.getId(), req.getPersonUuid(), true);
            List<Long> transactionIds = ledgerTransactionPersonMapper.selectList(Wrappers.<LedgerTransactionPerson>lambdaQuery()
                            .eq(LedgerTransactionPerson::getPersonId, person.getId()))
                    .stream()
                    .map(LedgerTransactionPerson::getTransactionId)
                    .toList();
            if (transactionIds.isEmpty()) {
                wrapper.eq(LedgerTransaction::getPayerPersonId, person.getId());
            } else {
                wrapper.and(w -> w.in(LedgerTransaction::getId, transactionIds)
                        .or()
                        .eq(LedgerTransaction::getPayerPersonId, person.getId()));
            }
        }

        IPage<LedgerTransaction> page = page(new Page<>(page(req), pageSize(req)), wrapper);
        List<TransactionResp> records = toRespList(ledger, page.getRecords());

        PageResp<TransactionResp> resp = new PageResp<>();
        resp.setPage(page.getCurrent());
        resp.setPageSize(page.getSize());
        resp.setTotal(page.getTotal());
        resp.setRecords(records);
        return resp;
    }

    @Override
    public TransactionResp create(String ledgerUuid, TransactionCreateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        boolean participating = TransactionSynchronizationManager.isActualTransactionActive();
        for (int attempt = 1; attempt <= MAX_CREATE_ATTEMPTS; attempt++) {
            try {
                TransactionResp response = createTransactions.execute(
                        status -> createAttempt(ledgerUuid, req, userId));
                if (response == null) {
                    throw new IllegalStateException("流水创建事务未返回结果");
                }
                return response;
            } catch (CreateOperationDuplicateSignal signal) {
                if (participating) {
                    throw new BusinessException(ErrorCode.CONFLICT, "并发状态变化，请重试原请求");
                }
                if (attempt == MAX_CREATE_ATTEMPTS) {
                    throw new BusinessException(ErrorCode.CONFLICT, "流水创建冲突，请重试");
                }
            }
        }
        throw new BusinessException(ErrorCode.CONFLICT, "流水创建冲突，请重试");
    }

    private TransactionResp createAttempt(String ledgerUuid, TransactionCreateReq req, Long userId) {
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember member = requireActiveMemberForUpdate(ledger.getId(), userId);
        if (!LedgerRoles.canCreateTransaction(member.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        validateType(req.getType());
        com.simon.ledger.common.InputValues.amount(req.getAmount());
        LedgerTransaction exists = findByClientOperationId(ledger.getId(), userId, req.getClientOperationId());
        if (exists != null) {
            Map<Long, UserAccount> lockedUsers = lockResponseUsers(exists);
            LockedPeople lockedPeople = lockCurrentTransactionPeople(exists);
            return toResp(
                    ledger,
                    exists,
                    lockedPeople.people(),
                    lockedUsers,
                    payerPersonUuidMap(lockedPeople.payer()));
        }
        String currencyCode = CurrencyRates.code(req.getCurrencyCode());
        requireConfiguredCurrency(ledger, currencyCode);
        String datePrecision = TransactionDatePrecisions.normalize(req.getDatePrecision());
        LocalDateTime happenedAt = TransactionDatePrecisions.happenedAt(
                req.getHappenedAt(), datePrecision);
        requireNotFuture(happenedAt);
        Map<Long, UserAccount> lockedUsers = lockUsers(Stream.of(userId));
        LockedPeople lockedPeople = lockRequestedPeople(
                ledger.getId(), req.getType(), req.getPayerPersonUuid(), req.getPersonUuids(), null);
        List<LedgerPerson> people = lockedPeople.people();
        LedgerPerson payer = lockedPeople.payer();
        SplitRules.SplitPlan splitPlan = SplitRules.resolve(
                req.getType(), req.getSplitMode(), req.getAmount(),
                people.stream().map(LedgerPerson::getUuid).toList(), req.getPersonShares());

        LedgerTransaction transaction = new LedgerTransaction();
        transaction.setUuid(IdUtil.fastSimpleUUID());
        transaction.setLedgerId(ledger.getId());
        transaction.setType(req.getType());
        transaction.setPayerPersonId(payer == null ? null : payer.getId());
        transaction.setSplitMode(splitPlan.mode());
        transaction.setAmount(req.getAmount());
        transaction.setCurrencyCode(currencyCode);
        transaction.setCategory(Objects.equals(SettlementRules.TYPE_SETTLEMENT, req.getType())
                ? SettlementRules.CATEGORY
                : req.getCategory().trim());
        transaction.setNote(normalize(req.getNote()));
        transaction.setDatePrecision(datePrecision);
        transaction.setCreatedByUserId(userId);
        transaction.setLastModifiedByUserId(null);
        transaction.setClientOperationId(req.getClientOperationId().trim());
        transaction.setVersion(1);
        transaction.setHappenedAt(happenedAt);
        try {
            save(transaction);
        } catch (DuplicateKeyException duplicate) {
            LedgerTransaction occupant = findByClientOperationId(
                    ledger.getId(), userId, transaction.getClientOperationId());
            if (occupant != null) {
                throw new CreateOperationDuplicateSignal(duplicate);
            }
            throw duplicate;
        }

        replacePeople(transaction.getId(), people, splitPlan);
        changeLogService.record(ledger.getId(), "transaction", transaction.getUuid(), "create", userId);
        return toResp(ledger, transaction, people, lockedUsers, payerPersonUuidMap(payer));
    }

    @Override
    public TransactionResp detail(String ledgerUuid, String transactionUuid) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireLedger(ledgerUuid);
        requireActiveMember(ledger.getId(), userId);
        LedgerTransaction transaction = requireTransaction(ledger.getId(), transactionUuid);
        return toResp(ledger, transaction, peopleByTransactionId(transaction.getId(), true), userMap(List.of(transaction)));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TransactionResp update(String ledgerUuid, String transactionUuid, TransactionUpdateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember member = requireActiveMemberForUpdate(ledger.getId(), userId);
        LedgerTransaction transaction = requireTransactionForMutation(ledger.getId(), transactionUuid);
        requireEditPermission(member, transaction, userId);
        if (transaction.getDeletedAt() != null || !Objects.equals(transaction.getVersion(), req.getVersion())) {
            throw transactionConflict(ledger, transaction, req.getVersion(), null);
        }
        validateType(req.getType());
        com.simon.ledger.common.InputValues.amount(req.getAmount());
        Map<Long, UserAccount> lockedUsers = lockMutationUsers(transaction, userId);
        LockedPeople lockedPeople = lockRequestedPeople(
                ledger.getId(), req.getType(), req.getPayerPersonUuid(), req.getPersonUuids(), transaction);
        List<LedgerPerson> people = lockedPeople.people();
        LedgerPerson payer = lockedPeople.payer();

        Long payerPersonId = payer == null ? null : payer.getId();
        String currencyCode = updateCurrencyCode(ledger, transaction, req.getCurrencyCode());
        String datePrecision = req.getDatePrecision() == null
                ? TransactionDatePrecisions.normalize(transaction.getDatePrecision())
                : TransactionDatePrecisions.normalize(req.getDatePrecision());
        LocalDateTime happenedAt = updateHappenedAt(transaction, req.getHappenedAt(), datePrecision);
        String category = Objects.equals(SettlementRules.TYPE_SETTLEMENT, req.getType())
                ? SettlementRules.CATEGORY
                : req.getCategory().trim();
        String note = normalize(req.getNote());
        LocalDateTime updatedAt = LocalDateTime.now();
        int nextVersion = req.getVersion() + 1;
        SplitRules.SplitPlan splitPlan = SplitRules.resolve(
                req.getType(), req.getSplitMode(), req.getAmount(),
                people.stream().map(LedgerPerson::getUuid).toList(), req.getPersonShares());
        int affected = baseMapper.update(null, Wrappers.<LedgerTransaction>lambdaUpdate()
                .eq(LedgerTransaction::getId, transaction.getId())
                .eq(LedgerTransaction::getVersion, req.getVersion())
                .isNull(LedgerTransaction::getDeletedAt)
                .set(LedgerTransaction::getType, req.getType())
                .set(LedgerTransaction::getPayerPersonId, payerPersonId)
                .set(LedgerTransaction::getSplitMode, splitPlan.mode())
                .set(LedgerTransaction::getAmount, req.getAmount())
                .set(LedgerTransaction::getCurrencyCode, currencyCode)
                .set(LedgerTransaction::getCategory, category)
                .set(LedgerTransaction::getNote, note)
                .set(LedgerTransaction::getDatePrecision, datePrecision)
                .set(LedgerTransaction::getHappenedAt, happenedAt)
                .set(LedgerTransaction::getLastModifiedByUserId, userId)
                .set(LedgerTransaction::getDeletedAt, null)
                .set(LedgerTransaction::getUpdatedAt, updatedAt)
                .set(LedgerTransaction::getVersion, nextVersion));
        if (affected == 0) {
            LedgerTransaction latest = reloadTransactionForUpdate(transaction.getId(), transactionUuid);
            requireEditPermission(member, latest, userId);
            throw transactionConflict(ledger, latest, req.getVersion(), lockedUsers);
        }
        applyUpdate(transaction, req, payerPersonId, userId, currencyCode, category, note,
                datePrecision, happenedAt, updatedAt, nextVersion, splitPlan.mode());

        replacePeople(transaction.getId(), people, splitPlan);
        changeLogService.record(ledger.getId(), "transaction", transaction.getUuid(), "update", userId);
        return toResp(ledger, transaction, people, lockedUsers, payerPersonUuidMap(payer));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public VersionMutationResp delete(String ledgerUuid, String transactionUuid, VersionDeleteReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember member = requireActiveMemberForUpdate(ledger.getId(), userId);
        LedgerTransaction transaction = requireTransactionForMutation(ledger.getId(), transactionUuid);
        requireEditPermission(member, transaction, userId);
        if (transaction.getDeletedAt() != null || !Objects.equals(transaction.getVersion(), req.getVersion())) {
            throw transactionConflict(ledger, transaction, req.getVersion(), null);
        }

        LocalDateTime updatedAt = LocalDateTime.now();
        int nextVersion = req.getVersion() + 1;
        int affected = baseMapper.update(null, Wrappers.<LedgerTransaction>lambdaUpdate()
                .eq(LedgerTransaction::getId, transaction.getId())
                .eq(LedgerTransaction::getVersion, req.getVersion())
                .isNull(LedgerTransaction::getDeletedAt)
                .set(LedgerTransaction::getDeletedAt, updatedAt)
                .set(LedgerTransaction::getLastModifiedByUserId, userId)
                .set(LedgerTransaction::getUpdatedAt, updatedAt)
                .set(LedgerTransaction::getVersion, nextVersion));
        if (affected == 0) {
            LedgerTransaction latest = reloadTransactionForUpdate(transaction.getId(), transactionUuid);
            requireEditPermission(member, latest, userId);
            throw transactionConflict(ledger, latest, req.getVersion(), null);
        }
        transaction.setDeletedAt(updatedAt);
        transaction.setLastModifiedByUserId(userId);
        transaction.setUpdatedAt(updatedAt);
        transaction.setVersion(nextVersion);
        changeLogService.record(ledger.getId(), "transaction", transaction.getUuid(), "delete", userId);
        return new VersionMutationResp(transaction.getUuid(), nextVersion, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TransactionResp restore(String ledgerUuid, String transactionUuid, TransactionUpdateReq req) {
        Long userId = StpUtil.getLoginIdAsLong();
        Ledger ledger = requireActiveLedgerForMutation(ledgerUuid);
        LedgerMember member = requireActiveMemberForUpdate(ledger.getId(), userId);
        LedgerTransaction transaction = requireTransactionForMutation(ledger.getId(), transactionUuid);
        requireEditPermission(member, transaction, userId);
        if (transaction.getDeletedAt() == null || !Objects.equals(transaction.getVersion(), req.getVersion())) {
            throw transactionConflict(ledger, transaction, req.getVersion(), null);
        }
        validateType(req.getType());
        com.simon.ledger.common.InputValues.amount(req.getAmount());
        Map<Long, UserAccount> lockedUsers = lockMutationUsers(transaction, userId);
        LockedPeople lockedPeople = lockRequestedPeople(
                ledger.getId(), req.getType(), req.getPayerPersonUuid(), req.getPersonUuids(), transaction);
        List<LedgerPerson> people = lockedPeople.people();
        LedgerPerson payer = lockedPeople.payer();

        Long payerPersonId = payer == null ? null : payer.getId();
        String currencyCode = updateCurrencyCode(ledger, transaction, req.getCurrencyCode());
        String datePrecision = req.getDatePrecision() == null
                ? TransactionDatePrecisions.normalize(transaction.getDatePrecision())
                : TransactionDatePrecisions.normalize(req.getDatePrecision());
        LocalDateTime happenedAt = updateHappenedAt(transaction, req.getHappenedAt(), datePrecision);
        String category = Objects.equals(SettlementRules.TYPE_SETTLEMENT, req.getType())
                ? SettlementRules.CATEGORY
                : req.getCategory().trim();
        String note = normalize(req.getNote());
        LocalDateTime updatedAt = LocalDateTime.now();
        int nextVersion = req.getVersion() + 1;
        SplitRules.SplitPlan splitPlan = SplitRules.resolve(
                req.getType(), req.getSplitMode(), req.getAmount(),
                people.stream().map(LedgerPerson::getUuid).toList(), req.getPersonShares());
        int affected;
        try {
            affected = baseMapper.update(null, Wrappers.<LedgerTransaction>lambdaUpdate()
                    .eq(LedgerTransaction::getId, transaction.getId())
                    .eq(LedgerTransaction::getVersion, req.getVersion())
                    .isNotNull(LedgerTransaction::getDeletedAt)
                    .set(LedgerTransaction::getType, req.getType())
                    .set(LedgerTransaction::getPayerPersonId, payerPersonId)
                    .set(LedgerTransaction::getSplitMode, splitPlan.mode())
                    .set(LedgerTransaction::getAmount, req.getAmount())
                    .set(LedgerTransaction::getCurrencyCode, currencyCode)
                    .set(LedgerTransaction::getCategory, category)
                    .set(LedgerTransaction::getNote, note)
                    .set(LedgerTransaction::getDatePrecision, datePrecision)
                    .set(LedgerTransaction::getHappenedAt, happenedAt)
                    .set(LedgerTransaction::getLastModifiedByUserId, userId)
                    .set(LedgerTransaction::getDeletedAt, null)
                    .set(LedgerTransaction::getUpdatedAt, updatedAt)
                    .set(LedgerTransaction::getVersion, nextVersion));
        } catch (DuplicateKeyException duplicate) {
            LedgerTransaction occupant = findByClientOperationId(
                    ledger.getId(), transaction.getCreatedByUserId(), transaction.getClientOperationId());
            if (occupant != null && !Objects.equals(occupant.getId(), transaction.getId())) {
                throw new BusinessException(
                        ErrorCode.CONFLICT, "clientOperationId 已被其他有效流水使用");
            }
            throw duplicate;
        }
        if (affected == 0) {
            LedgerTransaction latest = reloadTransactionForUpdate(transaction.getId(), transactionUuid);
            requireEditPermission(member, latest, userId);
            throw transactionConflict(ledger, latest, req.getVersion(), lockedUsers);
        }
        applyUpdate(transaction, req, payerPersonId, userId, currencyCode, category, note,
                datePrecision, happenedAt, updatedAt, nextVersion, splitPlan.mode());
        transaction.setDeletedAt(null);
        replacePeople(transaction.getId(), people, splitPlan);
        changeLogService.record(ledger.getId(), "transaction", transaction.getUuid(), "update", userId);
        return toResp(ledger, transaction, people, lockedUsers, payerPersonUuidMap(payer));
    }

    private LedgerTransaction findByClientOperationId(Long ledgerId, Long userId, String clientOperationId) {
        if (!StringUtils.hasText(clientOperationId)) {
            return null;
        }
        return baseMapper.selectOne(Wrappers.<LedgerTransaction>lambdaQuery()
                .eq(LedgerTransaction::getLedgerId, ledgerId)
                .eq(LedgerTransaction::getCreatedByUserId, userId)
                .eq(LedgerTransaction::getClientOperationId, clientOperationId.trim())
                .isNull(LedgerTransaction::getDeletedAt)
                .last("FOR UPDATE"));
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

    private LedgerTransaction requireTransaction(Long ledgerId, String transactionUuid) {
        LedgerTransaction transaction = lambdaQuery()
                .eq(LedgerTransaction::getLedgerId, ledgerId)
                .eq(LedgerTransaction::getUuid, transactionUuid)
                .isNull(LedgerTransaction::getDeletedAt)
                .one();
        if (transaction == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "流水不存在");
        }
        return transaction;
    }

    private LedgerTransaction requireTransactionForMutation(Long ledgerId, String transactionUuid) {
        LedgerTransaction transaction = baseMapper.selectOne(Wrappers.<LedgerTransaction>lambdaQuery()
                .eq(LedgerTransaction::getLedgerId, ledgerId)
                .eq(LedgerTransaction::getUuid, transactionUuid)
                .last("FOR UPDATE"));
        if (transaction == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "流水不存在");
        }
        return transaction;
    }

    private LedgerTransaction reloadTransactionForUpdate(Long transactionId, String transactionUuid) {
        LedgerTransaction latest = baseMapper.selectOne(Wrappers.<LedgerTransaction>lambdaQuery()
                .eq(LedgerTransaction::getId, transactionId)
                .last("FOR UPDATE"));
        if (latest == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "流水不存在: " + transactionUuid);
        }
        return latest;
    }

    private LedgerPerson requirePerson(Long ledgerId, String personUuid, boolean includeDeleted) {
        LambdaQueryWrapper<LedgerPerson> wrapper = Wrappers.<LedgerPerson>lambdaQuery()
                .eq(LedgerPerson::getLedgerId, ledgerId)
                .eq(LedgerPerson::getUuid, personUuid);
        if (!includeDeleted) {
            wrapper.isNull(LedgerPerson::getDeletedAt);
        }
        LedgerPerson person = ledgerPersonMapper.selectOne(wrapper);
        if (person == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "参与人不存在");
        }
        return person;
    }

    private LockedPeople lockRequestedPeople(
            Long ledgerId,
            Integer type,
            String payerPersonUuid,
            List<String> personUuids,
            LedgerTransaction historicalSource
    ) {
        List<String> participantUuids = normalizedPersonUuids(personUuids);
        if (participantUuids.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "参与人不能为空");
        }
        SettlementRules.validate(type, payerPersonUuid, participantUuids);
        String normalizedPayerUuid =
                (Objects.equals(TYPE_EXPENSE, type) || Objects.equals(SettlementRules.TYPE_SETTLEMENT, type))
                        && StringUtils.hasText(payerPersonUuid)
                ? payerPersonUuid.trim()
                : null;
        List<String> lockedUuids = Stream.concat(
                        participantUuids.stream(),
                        normalizedPayerUuid == null ? Stream.empty() : Stream.of(normalizedPayerUuid))
                .distinct()
                .toList();
        LambdaQueryWrapper<LedgerPerson> query = Wrappers.<LedgerPerson>lambdaQuery()
                .eq(LedgerPerson::getLedgerId, ledgerId)
                .in(LedgerPerson::getUuid, lockedUuids);
        if (historicalSource == null) {
            query.isNull(LedgerPerson::getDeletedAt);
        }
        List<LedgerPerson> lockedPeople = ledgerPersonMapper.selectList(query
                .orderByAsc(LedgerPerson::getId)
                .last("FOR UPDATE"));
        Map<String, LedgerPerson> peopleByUuid = lockedPeople.stream()
                .collect(Collectors.toMap(LedgerPerson::getUuid, Function.identity(), (a, b) -> a));
        Set<Long> historicalIds = lockedPeople.stream().anyMatch(person -> person.getDeletedAt() != null)
                ? historicalPersonIds(historicalSource)
                : Set.of();
        List<LedgerPerson> participants = participantUuids.stream()
                .map(peopleByUuid::get)
                .filter(person -> person != null
                        && (person.getDeletedAt() == null || historicalIds.contains(person.getId())))
                .toList();
        if (participants.size() != participantUuids.size()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "参与人不存在，或已删除人员不在本交易中");
        }
        LedgerPerson payer = normalizedPayerUuid == null ? null : peopleByUuid.get(normalizedPayerUuid);
        if (normalizedPayerUuid != null
                && (payer == null || (payer.getDeletedAt() != null && !historicalIds.contains(payer.getId())))) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "参与人不存在");
        }
        return new LockedPeople(participants, payer);
    }

    private Set<Long> historicalPersonIds(LedgerTransaction transaction) {
        Set<Long> ids = new LinkedHashSet<>();
        ledgerTransactionPersonMapper.selectList(Wrappers.<LedgerTransactionPerson>lambdaQuery()
                        .eq(LedgerTransactionPerson::getTransactionId, transaction.getId()))
                .forEach(relation -> ids.add(relation.getPersonId()));
        if (transaction.getPayerPersonId() != null) {
            ids.add(transaction.getPayerPersonId());
        }
        return ids;
    }

    private String updateCurrencyCode(Ledger ledger, LedgerTransaction transaction, String requested) {
        String normalizedRequest = requested == null ? "" : requested.trim().toUpperCase(java.util.Locale.ROOT);
        String existing = transaction.getCurrencyCode() == null
                ? ""
                : transaction.getCurrencyCode().trim().toUpperCase(java.util.Locale.ROOT);
        if (Objects.equals(normalizedRequest, existing)) {
            // Preserve legacy rows that predate strict currency validation. Editing
            // unrelated fields must not force a historical invalid code to change.
            return transaction.getCurrencyCode();
        }
        String code = CurrencyRates.code(requested);
        requireConfiguredCurrency(ledger, code);
        return code;
    }

    private LocalDateTime updateHappenedAt(
            LedgerTransaction transaction,
            LocalDateTime requested,
            String datePrecision
    ) {
        LocalDateTime happenedAt = TransactionDatePrecisions.happenedAt(requested, datePrecision);
        String existingPrecision = TransactionDatePrecisions.normalize(transaction.getDatePrecision());
        boolean changed = !Objects.equals(happenedAt, transaction.getHappenedAt())
                || !Objects.equals(datePrecision, existingPrecision);
        if (changed) {
            requireNotFuture(happenedAt);
        }
        return happenedAt;
    }

    private void requireConfiguredCurrency(Ledger ledger, String currencyCode) {
        // CNY is always the implicit reporting currency, even for legacy rows
        // whose stored base-currency metadata is incomplete.
        if ("CNY".equals(currencyCode)) {
            return;
        }
        if (!CurrencyRates.effective(ledger).containsKey(currencyCode)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "账本未配置 " + currencyCode + " 的汇率，请先在账本设置中补充");
        }
    }

    void requireNotFuture(LocalDateTime happenedAt) {
        if (happenedAt.isAfter(LocalDateTime.now(MAX_CLIENT_ZONE))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "发生时间不能晚于当前时间");
        }
    }

    private List<String> normalizedPersonUuids(List<String> personUuids) {
        return personUuids.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    private void replacePeople(
            Long transactionId,
            List<LedgerPerson> people,
            SplitRules.SplitPlan splitPlan
    ) {
        ledgerTransactionPersonMapper.delete(Wrappers.<LedgerTransactionPerson>lambdaQuery()
                .eq(LedgerTransactionPerson::getTransactionId, transactionId));
        LocalDateTime now = LocalDateTime.now();
        for (LedgerPerson person : people) {
            LedgerTransactionPerson relation = new LedgerTransactionPerson();
            relation.setTransactionId(transactionId);
            relation.setPersonId(person.getId());
            SplitRules.Share share = splitPlan.shares().get(person.getUuid());
            if (share != null) {
                relation.setShareAmount(share.amount());
                relation.setShareRatio(share.ratio());
            }
            relation.setCreatedAt(now);
            ledgerTransactionPersonMapper.insert(relation);
        }
    }

    private List<LedgerPerson> peopleByTransactionId(Long transactionId, boolean includeDeleted) {
        List<Long> personIds = ledgerTransactionPersonMapper.selectList(Wrappers.<LedgerTransactionPerson>lambdaQuery()
                        .eq(LedgerTransactionPerson::getTransactionId, transactionId))
                .stream()
                .map(LedgerTransactionPerson::getPersonId)
                .toList();
        if (personIds.isEmpty()) {
            return List.of();
        }
        LambdaQueryWrapper<LedgerPerson> wrapper = Wrappers.<LedgerPerson>lambdaQuery()
                .in(LedgerPerson::getId, personIds);
        if (!includeDeleted) {
            wrapper.isNull(LedgerPerson::getDeletedAt);
        }
        return ledgerPersonMapper.selectList(wrapper);
    }

    private LockedPeople lockCurrentTransactionPeople(LedgerTransaction transaction) {
        List<LedgerTransactionPerson> relations = ledgerTransactionPersonMapper.selectList(
                Wrappers.<LedgerTransactionPerson>lambdaQuery()
                        .eq(LedgerTransactionPerson::getTransactionId, transaction.getId())
                        .orderByAsc(LedgerTransactionPerson::getId)
                        .last("FOR UPDATE"));
        List<Long> personIds = Stream.concat(
                        relations.stream().map(LedgerTransactionPerson::getPersonId),
                        transaction.getPayerPersonId() == null
                                ? Stream.empty()
                                : Stream.of(transaction.getPayerPersonId()))
                .distinct()
                .sorted()
                .toList();
        if (personIds.isEmpty()) {
            return new LockedPeople(List.of(), null);
        }
        Map<Long, LedgerPerson> peopleById = ledgerPersonMapper.selectList(
                        Wrappers.<LedgerPerson>lambdaQuery()
                                .in(LedgerPerson::getId, personIds)
                                .orderByAsc(LedgerPerson::getId)
                                .last("FOR UPDATE"))
                .stream()
                .collect(Collectors.toMap(LedgerPerson::getId, Function.identity(), (a, b) -> a));
        List<LedgerPerson> people = relations.stream()
                .map(relation -> peopleById.get(relation.getPersonId()))
                .filter(Objects::nonNull)
                .toList();
        return new LockedPeople(people, peopleById.get(transaction.getPayerPersonId()));
    }

    private Map<Long, List<LedgerPerson>> peopleMapByTransactionIds(List<Long> transactionIds) {
        if (transactionIds.isEmpty()) {
            return Map.of();
        }
        List<LedgerTransactionPerson> relations = ledgerTransactionPersonMapper.selectList(Wrappers.<LedgerTransactionPerson>lambdaQuery()
                .in(LedgerTransactionPerson::getTransactionId, transactionIds));
        List<Long> personIds = relations.stream()
                .map(LedgerTransactionPerson::getPersonId)
                .distinct()
                .toList();
        if (personIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, LedgerPerson> personMap = ledgerPersonMapper.selectList(Wrappers.<LedgerPerson>lambdaQuery()
                        .in(LedgerPerson::getId, personIds))
                .stream()
                .collect(Collectors.toMap(LedgerPerson::getId, Function.identity(), (a, b) -> a));

        return relations.stream()
                .filter(relation -> personMap.containsKey(relation.getPersonId()))
                .collect(Collectors.groupingBy(
                        LedgerTransactionPerson::getTransactionId,
                        LinkedHashMap::new,
                        Collectors.mapping(relation -> personMap.get(relation.getPersonId()), Collectors.toList())
                ));
    }

    private List<TransactionResp> toRespList(Ledger ledger, List<LedgerTransaction> transactions) {
        List<Long> transactionIds = transactions.stream().map(LedgerTransaction::getId).toList();
        Map<Long, List<LedgerPerson>> peopleMap = peopleMapByTransactionIds(transactionIds);
        Map<Long, String> payerPersonUuidMap = payerPersonUuidMap(transactions);
        Map<Long, UserAccount> userMap = userMap(transactions);
        return transactions.stream()
                .map(transaction -> toResp(ledger, transaction, peopleMap.getOrDefault(transaction.getId(), List.of()), userMap, payerPersonUuidMap))
                .toList();
    }

    private TransactionResp toResp(
            Ledger ledger,
            LedgerTransaction transaction,
            List<LedgerPerson> people,
            Map<Long, UserAccount> userMap
    ) {
        return toResp(ledger, transaction, people, userMap, payerPersonUuidMap(List.of(transaction)));
    }

    private TransactionResp toResp(
            Ledger ledger,
            LedgerTransaction transaction,
            List<LedgerPerson> people,
            Map<Long, UserAccount> userMap,
            Map<Long, String> payerPersonUuidMap
    ) {
        TransactionResp resp = new TransactionResp();
        resp.setUuid(transaction.getUuid());
        resp.setLedgerUuid(ledger.getUuid());
        resp.setType(transaction.getType());
        resp.setPayerPersonUuid(payerPersonUuid(transaction, payerPersonUuidMap));
        resp.setSplitMode(transaction.getSplitMode() == null ? SplitRules.EQUAL : transaction.getSplitMode());
        resp.setAmount(transaction.getAmount());
        resp.setCurrencyCode(transaction.getCurrencyCode());
        resp.setCategory(transaction.getCategory());
        resp.setNote(transaction.getNote());
        resp.setDatePrecision(TransactionDatePrecisions.normalize(transaction.getDatePrecision()));
        resp.setCreatedByUserUuid(userUuid(userMap, transaction.getCreatedByUserId()));
        resp.setCreatedByNickname(userNickname(userMap, transaction.getCreatedByUserId()));
        resp.setCreatedByAvatar(userAvatar(userMap, transaction.getCreatedByUserId()));
        resp.setLastModifiedByUserUuid(userUuid(userMap, transaction.getLastModifiedByUserId()));
        resp.setLastModifiedByNickname(transaction.getLastModifiedByUserId() == null
                ? null : userNickname(userMap, transaction.getLastModifiedByUserId()));
        resp.setLastModifiedByAvatar(userAvatar(userMap, transaction.getLastModifiedByUserId()));
        resp.setClientOperationId(transaction.getClientOperationId());
        resp.setVersion(transaction.getVersion());
        resp.setHappenedAt(transaction.getHappenedAt());
        resp.setCreatedAt(transaction.getCreatedAt());
        resp.setUpdatedAt(transaction.getUpdatedAt());
        resp.setPersonUuids(people.stream().map(LedgerPerson::getUuid).toList());
        List<LedgerTransactionPerson> relations = ledgerTransactionPersonMapper.selectList(
                Wrappers.<LedgerTransactionPerson>lambdaQuery()
                        .eq(LedgerTransactionPerson::getTransactionId, transaction.getId()));
        Map<Long, LedgerTransactionPerson> relationByPersonId = relations.stream()
                .collect(Collectors.toMap(
                        LedgerTransactionPerson::getPersonId,
                        Function.identity(),
                        (left, right) -> left));
        resp.setPersonShares(people.stream().map(person -> {
            LedgerTransactionPerson relation = relationByPersonId.get(person.getId());
            TransactionShareResp share = new TransactionShareResp();
            share.setPersonUuid(person.getUuid());
            share.setShareAmount(relation == null ? null : relation.getShareAmount());
            share.setShareRatio(relation == null ? null : relation.getShareRatio());
            return share;
        }).toList());
        return resp;
    }

    private Map<Long, UserAccount> userMap(List<LedgerTransaction> transactions) {
        List<Long> userIds = transactions.stream()
                .flatMap(transaction -> Stream.of(transaction.getCreatedByUserId(), transaction.getLastModifiedByUserId()))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userAccountMapper.selectList(Wrappers.<UserAccount>lambdaQuery().in(UserAccount::getId, userIds))
                .stream()
                .collect(Collectors.toMap(UserAccount::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, UserAccount> lockMutationUsers(LedgerTransaction transaction, Long userId) {
        return lockUsers(Stream.of(
                transaction.getCreatedByUserId(), transaction.getLastModifiedByUserId(), userId));
    }

    private Map<Long, UserAccount> lockResponseUsers(LedgerTransaction transaction) {
        return lockUsers(Stream.of(
                transaction.getCreatedByUserId(), transaction.getLastModifiedByUserId()));
    }

    private Map<Long, UserAccount> lockUsers(Stream<Long> requestedUserIds) {
        List<Long> userIds = requestedUserIds
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userAccountMapper.selectList(Wrappers.<UserAccount>lambdaQuery()
                        .in(UserAccount::getId, userIds)
                        .orderByAsc(UserAccount::getId)
                        .last("FOR UPDATE"))
                .stream()
                .collect(Collectors.toMap(UserAccount::getId, Function.identity(), (a, b) -> a));
    }

    private String userUuid(Map<Long, UserAccount> userMap, Long userId) {
        if (userId == null) {
            return null;
        }
        UserAccount user = userMap.get(userId);
        return user == null ? null : user.getUuid();
    }

    private String userNickname(Map<Long, UserAccount> userMap, Long userId) {
        if (userId == null) {
            return "已注销用户";
        }
        UserAccount user = userMap.get(userId);
        return user == null ? null : user.getNickname();
    }

    private String userAvatar(Map<Long, UserAccount> userMap, Long userId) {
        if (userId == null) {
            return null;
        }
        UserAccount user = userMap.get(userId);
        return user == null ? null : user.getAvatar();
    }

    private Map<Long, String> payerPersonUuidMap(List<LedgerTransaction> transactions) {
        List<Long> payerPersonIds = transactions.stream()
                .map(LedgerTransaction::getPayerPersonId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (payerPersonIds.isEmpty()) {
            return Map.of();
        }
        return ledgerPersonMapper.selectList(Wrappers.<LedgerPerson>lambdaQuery().in(LedgerPerson::getId, payerPersonIds))
                .stream()
                .collect(Collectors.toMap(LedgerPerson::getId, LedgerPerson::getUuid, (a, b) -> a));
    }

    private Map<Long, String> payerPersonUuidMap(LedgerPerson payer) {
        if (payer == null) {
            return Map.of();
        }
        return Map.of(payer.getId(), payer.getUuid());
    }

    private String payerPersonUuid(LedgerTransaction transaction, Map<Long, String> payerPersonUuidMap) {
        Long payerPersonId = transaction.getPayerPersonId();
        if (payerPersonId == null) {
            return null;
        }
        return payerPersonUuidMap.get(payerPersonId);
    }

    private void requireEditPermission(LedgerMember member, LedgerTransaction transaction, Long userId) {
        if (LedgerRoles.canEditAnyTransaction(member.getRole())) {
            return;
        }
        if (LedgerRoles.EDITOR.equals(member.getRole()) && Objects.equals(transaction.getCreatedByUserId(), userId)) {
            return;
        }
        throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    private void applyUpdate(
            LedgerTransaction transaction,
            TransactionUpdateReq req,
            Long payerPersonId,
            Long userId,
            String currencyCode,
            String category,
            String note,
            String datePrecision,
            LocalDateTime happenedAt,
            LocalDateTime updatedAt,
            int nextVersion,
            String splitMode
    ) {
        transaction.setType(req.getType());
        transaction.setPayerPersonId(payerPersonId);
        transaction.setSplitMode(splitMode);
        transaction.setAmount(req.getAmount());
        transaction.setCurrencyCode(currencyCode);
        transaction.setCategory(category);
        transaction.setNote(note);
        transaction.setDatePrecision(datePrecision);
        transaction.setHappenedAt(happenedAt);
        transaction.setLastModifiedByUserId(userId);
        transaction.setUpdatedAt(updatedAt);
        transaction.setVersion(nextVersion);
    }

    private VersionConflictException transactionConflict(
            Ledger ledger,
            LedgerTransaction transaction,
            Integer submittedVersion,
            Map<Long, UserAccount> prelockedUsers
    ) {
        Map<Long, UserAccount> lockedUsers = prelockedUsers == null
                ? lockResponseUsers(transaction)
                : prelockedUsers;
        LockedPeople lockedPeople = lockCurrentTransactionPeople(transaction);
        TransactionResp snapshot = toResp(
                ledger,
                transaction,
                lockedPeople.people(),
                lockedUsers,
                payerPersonUuidMap(lockedPeople.payer()));
        return new VersionConflictException(new ConflictResp(
                "transaction",
                transaction.getUuid(),
                submittedVersion,
                transaction.getVersion(),
                transaction.getDeletedAt() != null,
                snapshot
        ));
    }

    private void validateType(Integer type) {
        if (!Objects.equals(TYPE_EXPENSE, type) && !Objects.equals(TYPE_INCOME, type)
                && !Objects.equals(SettlementRules.TYPE_SETTLEMENT, type)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "流水类型不正确");
        }
    }

    private PageResp<TransactionResp> emptyPage(TransactionListReq req) {
        PageResp<TransactionResp> resp = new PageResp<>();
        resp.setPage(page(req));
        resp.setPageSize(pageSize(req));
        resp.setTotal(0);
        resp.setRecords(List.of());
        return resp;
    }

    private long page(TransactionListReq req) {
        if (req.getPage() == null || req.getPage() < 1) {
            return 1;
        }
        return req.getPage();
    }

    private long pageSize(TransactionListReq req) {
        if (req.getPageSize() == null || req.getPageSize() < 1) {
            return 20;
        }
        return Math.min(req.getPageSize(), 100);
    }

    private String normalize(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private record LockedPeople(List<LedgerPerson> people, LedgerPerson payer) {
    }

    private static final class CreateOperationDuplicateSignal extends RuntimeException {
        private CreateOperationDuplicateSignal(DuplicateKeyException cause) {
            super(cause);
        }
    }
}
