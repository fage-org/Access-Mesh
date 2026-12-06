package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.access.infrastructure.LockObserveSupport;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.projection.PermConstants;
import cn.ac.fage.accessmesh.access.role.entity.UserRole;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.role.mapper.UserRoleMapper;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SubjectDomainServiceImplTest {

    @Mock private UserRoleMapper userRoleMapper;
    @Mock private cn.ac.fage.accessmesh.access.role.mapper.UserRoleQueryMapper userRoleQueryMapper;
    @Mock private AbstractRoleMapper abstractRoleMapper;
    @Mock private AbstractUserMapper abstractUserMapper;
    @Mock private CacheService cacheService;
    @Mock private LockObserveSupport lockObservation;

    private SubjectDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SubjectDomainServiceImpl(
            abstractUserMapper,
            abstractRoleMapper,
            userRoleMapper,
            userRoleQueryMapper,
            cacheService,
            lockObservation
        );
        // T-ACCESS-008：beginRead 委托真实实现——mock 默认返回 null 令牌会导致
        // putBatch(token) 断言失真
        org.mockito.Mockito.lenient().when(cacheService.beginRead(any(
                cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry.class)))
            .thenAnswer(inv -> new cn.ac.fage.accessmesh.common.cache.DefaultCacheService(
                null, null, new cn.ac.fage.accessmesh.common.cache.CacheProperties())
                .beginRead(inv.getArgument(0)));
    }

    @AfterEach
    void clearTransaction() {
        org.springframework.transaction.support.TransactionSynchronizationManager.clear();
    }

    /**
     * T-ACCESS-166：主体锁取得后记录等待耗时（锁名 subject、携带租户与取锁起点），
     * 供 LockObserveSupport 输出等待日志并登记事务结束时的持锁耗时。
     */
    @Test
    void lockUserWritesShouldRecordWaitObservationAfterAcquiringTheLock() {
        org.springframework.transaction.support.TransactionSynchronizationManager
            .setActualTransactionActive(true);
        when(lockObservation.remainingWaitBudget("subject:1", null)).thenReturn(Duration.ofSeconds(8));
        when(lockObservation.start()).thenReturn(42L);
        when(abstractUserMapper.currentLockTimeout()).thenReturn("0");

        service.lockUserWrites(1L);

        var order = org.mockito.Mockito.inOrder(lockObservation, abstractUserMapper);
        order.verify(lockObservation).start();
        order.verify(abstractUserMapper).currentLockTimeout();
        order.verify(abstractUserMapper).setLocalLockTimeout("8000ms");
        order.verify(abstractUserMapper).lockUserWrites(1L);
        order.verify(abstractUserMapper).setLocalLockTimeout("0");
        order.verify(lockObservation).acquired("subject", 1L, 42L);
    }

    @Test
    void lockUserWritesShouldTranslatePostgresLockTimeoutToLockBusyException() {
        org.springframework.transaction.support.TransactionSynchronizationManager
            .setActualTransactionActive(true);
        when(lockObservation.remainingWaitBudget("subject:1", null)).thenReturn(Duration.ofMillis(200));
        when(lockObservation.start()).thenReturn(42L);
        when(abstractUserMapper.currentLockTimeout()).thenReturn("0");
        when(abstractUserMapper.lockUserWrites(1L)).thenThrow(
            new RuntimeException("lock timeout", new SQLException("canceling statement due to lock timeout", "55P03")));

        assertThrows(LockBusyException.class, () -> service.lockUserWrites(1L));

        verify(lockObservation, never()).acquired(any(), any(), anyLong());
    }

    @Test
    void lockUserWritesShouldRefuseOutsideTransactionWithoutTouchingTheLock() {
        assertThrows(IllegalStateException.class, () -> service.lockUserWrites(1L));

        verify(abstractUserMapper, never()).lockUserWrites(anyLong());
        verify(lockObservation, never()).acquired(any(), any(), anyLong());
    }

    @Test
    void batchResolveEffectiveRolesShouldUseBatchCacheGetAndPut() {
        Set<Long> userIds = new LinkedHashSet<>(Set.of(1L, 2L));

        when(cacheService.getBatch(AccessCacheCatalog.EFFECTIVE_ROLES, 1L, userIds))
            .thenReturn(Map.of(1L, Set.of(10L)));
        when(userRoleMapper.selectValidByUserIdsWithValidity(eq(1L), eq(Set.of(2L)), any(LocalDateTime.class)))
            .thenReturn(List.of());

        Map<Long, Set<Long>> result = service.batchResolveEffectiveRoles(1L, userIds);

        assertEquals(Set.of(10L), result.get(1L));
        assertEquals(Set.of(), result.get(2L));
        verify(cacheService).getBatch(AccessCacheCatalog.EFFECTIVE_ROLES, 1L, userIds);
        // T-ACCESS-008：回填走读取令牌（剩余 TTL），验证令牌绑定同一 catalog
        var tokenCaptor = org.mockito.ArgumentCaptor.forClass(
            cn.ac.fage.accessmesh.common.cache.CacheReadToken.class);
        verify(cacheService).putBatch(tokenCaptor.capture(), eq(1L), eq(Map.of(2L, Set.of())));
        assertEquals(AccessCacheCatalog.EFFECTIVE_ROLES, tokenCaptor.getValue().catalog());
    }

    /**
     * T-PERM-123：GROUP_ROLE 运行时展开退役——user_role 中 target_type='GROUP_ROLE' 的存量绑定行
     * 被忽略：有效角色与原始持有候选都只含直接持有，角色表只读一次启用状态，不再查询组角色树。
     * 旧实现经组树展开把组内基础角色计入持有（本用例在旧实现下失败）。
     */
    @Test
    void legacyGroupBindingShouldBeIgnoredByEffectiveRolesAndRawHoldings() {
        UserRole direct = new UserRole();
        direct.setAbstractUserId(1L);
        direct.setTargetType(PermConstants.TargetType.ROLE);
        direct.setTargetId(30L);
        UserRole legacyGroupBinding = new UserRole();
        legacyGroupBinding.setAbstractUserId(1L);
        legacyGroupBinding.setTargetType(PermConstants.TargetType.GROUP_ROLE);
        legacyGroupBinding.setTargetId(10L);
        when(userRoleMapper.selectValidByUserIdsWithValidity(eq(1L), eq(Set.of(1L)), any(LocalDateTime.class)))
            .thenReturn(List.of(direct, legacyGroupBinding));
        when(userRoleMapper.selectValidByUserIdsUnexpired(eq(1L), eq(Set.of(1L)), any()))
            .thenReturn(List.of(direct, legacyGroupBinding));
        when(abstractRoleMapper.selectEnabledIdsByIds(eq(1L), any()))
            .thenAnswer(inv -> List.copyOf(inv.<Set<Long>>getArgument(1)));

        assertEquals(Set.of(30L), service.batchResolveEffectiveRoles(1L, Set.of(1L)).get(1L));
        assertEquals(Set.of(new SubjectDomainService.RawHolding(30L, null, null)),
            service.batchResolveRawHoldings(1L, Set.of(1L)).get(1L));
        // 角色表只在有效角色解析时读一次启用状态：原始持有候选装载不触碰角色表（无组树查询）
        verify(abstractRoleMapper).selectEnabledIdsByIds(eq(1L), any());
        org.mockito.Mockito.verifyNoMoreInteractions(abstractRoleMapper);
    }

    /**
     * T-ACCESS-017 特征测试（链路 3）：缓存全命中时必须零 SQL、零回填——
     * EFFECTIVE_ROLES 全 hit 是快照链路的常态路径，任何回源都会放大 DB 压力。
     */
    @Test
    void batchResolveEffectiveRolesShouldSkipDbAndBackfillWhenAllCached() {
        Set<Long> userIds = Set.of(1L, 2L);

        when(cacheService.getBatch(AccessCacheCatalog.EFFECTIVE_ROLES, 1L, userIds))
            .thenReturn(Map.of(1L, Set.of(10L), 2L, Set.of(20L)));

        Map<Long, Set<Long>> result = service.batchResolveEffectiveRoles(1L, userIds);

        assertEquals(Set.of(10L), result.get(1L));
        assertEquals(Set.of(20L), result.get(2L));
        verify(userRoleMapper, never()).selectValidByUserIdsWithValidity(anyLong(), any(), any(LocalDateTime.class));
        // 零回填：两个 putBatch 重载（token / catalog）都不得调用，
        // 全 hit 也不应进入 miss 分支（beginRead 仅在存在未命中用户时发起）
        verify(cacheService, never()).putBatch(any(cn.ac.fage.accessmesh.common.cache.CacheReadToken.class), anyLong(), any());
        verify(cacheService, never()).putBatch(any(cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry.class), anyLong(), any());
        verify(cacheService, never()).beginRead(any());
    }

    @Test
    void invalidateRoleCacheBatchShouldDelegateToBatchEvict() {
        Set<Long> userIds = Set.of(1L, 2L, 3L);

        service.invalidateRoleCacheBatch(1L, userIds);

        verify(cacheService).evictBatch(AccessCacheCatalog.EFFECTIVE_ROLES, 1L, userIds);
    }

    /**
     * T-PERM-018：批量失效多角色关联用户缓存，按直接持有一次反查、一次 evictBatch（消除按角色循环 N+1）。
     * T-PERM-123：存量组绑定与祖先组不再参与反查。
     */
    @Test
    void invalidateRoleCacheByRolesShouldBatchLoadDirectUsersOnly() {
        Set<Long> roleIds = Set.of(20L, 21L);

        UserRole directRel = new UserRole();
        directRel.setAbstractUserId(1L);
        when(userRoleMapper.selectValidByTargetIdsAndType(1L, roleIds, PermConstants.TargetType.ROLE))
            .thenReturn(List.of(directRel));

        service.invalidateRoleCacheByRoles(1L, roleIds);

        verify(cacheService).evictBatch(eq(AccessCacheCatalog.EFFECTIVE_ROLES), eq(1L), eq(Set.of(1L)));
        // 只按 ROLE 直绑反查一次：不查组绑定、不查祖先组
        verify(userRoleMapper).selectValidByTargetIdsAndType(1L, roleIds, PermConstants.TargetType.ROLE);
        org.mockito.Mockito.verifyNoMoreInteractions(userRoleMapper);
        org.mockito.Mockito.verifyNoInteractions(abstractRoleMapper);
    }

    @Test
    void invalidateRoleCacheByRolesShouldSkipEvictWhenNoDirectUsers() {
        Set<Long> roleIds = Set.of(20L);

        when(userRoleMapper.selectValidByTargetIdsAndType(1L, roleIds, PermConstants.TargetType.ROLE))
            .thenReturn(List.of());

        service.invalidateRoleCacheByRoles(1L, roleIds);

        verify(cacheService, never()).evictBatch(any(), anyLong(), any());
        org.mockito.Mockito.verifyNoInteractions(abstractRoleMapper);
    }

    @Test
    void invalidateRoleCacheByRolesShouldNoopOnEmptyRoleIds() {
        service.invalidateRoleCacheByRoles(1L, Set.of());

        verifyNoInteractionsAll();
    }

    @Test
    void updateUserRoleWindowsMustThrowConcurrentConflictWhenRowCountMismatch() {
        // 装载后行被并发软删/改 owner/改 relation → 更新行数不齐：并发冲突语义（20072），
        // 非 20027 参数校验（T-ADMIN-030 外评处置——旧实现报 VALIDATION_FAILED 本用例失败）
        UserRole row = new UserRole();
        row.setId(7L);
        row.setAbstractUserId(1L);
        row.setTargetId(2L);
        when(userRoleMapper.batchUpdateWindows(eq(1L), anyList(), eq(9L), any(LocalDateTime.class)))
            .thenReturn(0);
        BizException ex = assertThrows(BizException.class,
            () -> service.updateUserRoleWindows(1L, List.of(row), 9L, LocalDateTime.now()));
        assertEquals(AccessErrorCode.USER_ROLE_CONCURRENT_CONFLICT.getCode(), ex.getErrorCode());
    }

    private void verifyNoInteractionsAll() {
        org.mockito.Mockito.verifyNoInteractions(userRoleMapper, abstractRoleMapper, cacheService);
    }
}
