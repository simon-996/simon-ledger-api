package com.simon.ledger.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.simon.ledger.dto.resp.AdminUserRecordResp;
import com.simon.ledger.dto.resp.PageResp;
import com.simon.ledger.entity.AdminUser;
import com.simon.ledger.entity.Ledger;
import com.simon.ledger.entity.LedgerMember;
import com.simon.ledger.entity.UserAccount;
import com.simon.ledger.mapper.AdminOperationLogMapper;
import com.simon.ledger.mapper.AdminUserMapper;
import com.simon.ledger.mapper.LedgerChangeLogMapper;
import com.simon.ledger.mapper.LedgerMapper;
import com.simon.ledger.mapper.LedgerMemberMapper;
import com.simon.ledger.mapper.UserAccountMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminJoinedCountTests {

    @Mock private AdminOperationLogMapper operationLogMapper;
    @Mock private UserAccountMapper userAccountMapper;
    @Mock private LedgerMapper ledgerMapper;
    @Mock private LedgerMemberMapper ledgerMemberMapper;
    @Mock private AdminUserMapper adminUserMapper;

    private AdminServiceImpl service;

    @BeforeEach
    void setup() {
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(LedgerMember.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    LedgerMember.class);
        }
        service = new AdminServiceImpl(operationLogMapper, userAccountMapper, ledgerMapper,
                ledgerMemberMapper, null, null, null, null, null, null, null,
                new com.simon.ledger.common.ClientIpResolver("127.0.0.1/32"));
        ReflectionTestUtils.setField(service, "baseMapper", adminUserMapper);
    }

    @Test
    void joinedCountOnlyIncludesActiveNonOwnerMembershipsInLiveLedgers() {
        AdminUser admin = new AdminUser();
        admin.setId(2L);
        admin.setStatus(1);
        when(adminUserMapper.selectById(2L)).thenReturn(admin);

        UserAccount user = new UserAccount();
        user.setId(9L);
        user.setUuid("user-9");
        user.setNickname("测试用户");
        user.setEmail("user9@example.test");
        user.setStatus(1);
        user.setAiBookkeepingEnabled(true);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        Page<UserAccount> page = new Page<>(1, 20);
        page.setRecords(java.util.List.of(user));
        page.setTotal(1);
        when(userAccountMapper.selectPage(any(), any())).thenReturn(page);
        when(ledgerMapper.selectCount(any())).thenReturn(1L);
        when(ledgerMemberMapper.selectCount(any())).thenReturn(0L);

        try (MockedStatic<StpUtil> login = mockStatic(StpUtil.class)) {
            login.when(StpUtil::getLoginId).thenReturn("admin:2");
            PageResp<AdminUserRecordResp> result = service.users(null, null, 1, 20);
            assertEquals(1, result.getRecords().size());
            assertEquals(1L, result.getRecords().get(0).getLedgerCount());
            assertEquals(0L, result.getRecords().get(0).getJoinedCount());
        }

        ArgumentCaptor<Wrapper<LedgerMember>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(ledgerMemberMapper).selectCount(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("role"));
        assertTrue(sql.contains("status"));
        assertTrue(sql.contains("deleted_at"));
        assertTrue(sql.contains("ledger_member.ledger_id"));
        assertTrue(sql.contains("l.deleted_at IS NULL"));
    }
}
