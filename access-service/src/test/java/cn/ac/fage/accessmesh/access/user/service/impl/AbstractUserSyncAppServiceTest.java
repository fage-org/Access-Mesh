package cn.ac.fage.accessmesh.access.user.service.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp;
import cn.ac.fage.accessmesh.access.user.entity.AbstractUser;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadataDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.role.entity.UserRole;
import cn.ac.fage.accessmesh.access.sync.SyncAuthVerifier;
import cn.ac.fage.accessmesh.access.sync.SyncResultBuilder;
import cn.ac.fage.accessmesh.access.sync.guard.SyncTypeGuard;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AbstractUserSyncAppServiceImpl} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AbstractUserSyncAppServiceTest {

    private static final Long TENANT_ID = 1L;
    private static final String SOURCE_SERVICE = "example-service";
    private static final LocalDateTime OCCURRED_AT = LocalDateTime.of(2026, 1, 1, 0, 0);

    @Mock
    private SyncMetadataDomainService syncMetadataDomainService;
    @Mock
    private TypeResolutionService typeResolutionService;
    @Mock
    private AbstractUserMapper abstractUserMapper;
    @Mock
    private HttpServletRequest httpRequest;
    @Mock
    private SyncTypeGuard syncTypeGuard;
    @Mock
    private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjects;
    @Mock
    private cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport locks;
    @Mock
    private cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService projectionCleanup;
    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        AccessRequestContext.clear();
    }

    private AbstractUserSyncAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AbstractUserSyncAppServiceImpl(syncMetadataDomainService,
                typeResolutionService, abstractUserMapper, JsonMapper.builder().configureForJackson2().build(), new cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionGuard(), syncTypeGuard, subjects, locks, projectionCleanup);

        org.mockito.Mockito.lenient().when(syncTypeGuard.validate(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
    }

    private AbstractUserSyncReq upsertReq() {
        return new AbstractUserSyncReq("UPSERT", "USER", "u1",
                "User One", Boolean.TRUE, null,
                SOURCE_SERVICE, "user", "u1",
                new SyncVersionRef(OCCURRED_AT, 1L));
    }

    private void mockHeaderMatch() {
        AccessRequestContext.bind(RequestContext.service(TENANT_ID, SOURCE_SERVICE));
    }

    @Test
    void shouldReturnApplied_whenUpsertNewVersion() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractUserMapper.selectByTypeAndExternalId(TENANT_ID, 0, "u1")).thenReturn(null);
        lenient().when(abstractUserMapper.insert(any(AbstractUser.class))).thenReturn(1);

        SyncResultResp resp = service.sync(TENANT_ID, upsertReq(), httpRequest);

        assertThat(resp.accepted()).isTrue();
        assertThat(resp.applied()).isTrue();
        assertThat(resp.stale()).isFalse();
        assertThat(resp.retryClass()).isNull();
    }

    @Test
    void shouldReturnStale_whenVersionStale() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.STALE);

        SyncResultResp resp = service.sync(TENANT_ID, upsertReq(), httpRequest);

        assertThat(resp.accepted()).isTrue();
        assertThat(resp.applied()).isFalse();
        assertThat(resp.stale()).isTrue();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_STALE_VERSION);
        assertThat(resp.reason()).isEqualTo(SyncResultBuilder.REASON_STALE);
    }

    @Test
    void shouldRejectInternalSourceService() {
        AbstractUserSyncReq req = new AbstractUserSyncReq("UPSERT", "USER", "u1",
                "User One", Boolean.TRUE, null,
                "admin-service", "user", "u1",
                new SyncVersionRef(OCCURRED_AT, 1L));
        AccessRequestContext.bind(RequestContext.service(TENANT_ID, "admin-service"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.sync(TENANT_ID, req, httpRequest))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class);
    }

    @Test
    void shouldReturnSecurityDenied_whenSourceServiceMismatch() {
        AccessRequestContext.bind(RequestContext.service(TENANT_ID, "other-service"));

        SyncResultResp resp = service.sync(TENANT_ID, upsertReq(), httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.applied()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_SECURITY_DENIED);
    }

    @Test
    void shouldReturnNonRetryable_whenInvalidOperation() {
        mockHeaderMatch();
        AbstractUserSyncReq req = new AbstractUserSyncReq("REPLACE", "USER", "u1",
                "User One", Boolean.TRUE, null,
                SOURCE_SERVICE, null, null,
                new SyncVersionRef(OCCURRED_AT, 1L));

        SyncResultResp resp = service.sync(TENANT_ID, req, httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(resp.reason()).contains("invalid operation");
    }

    @Test
    void shouldBackfillTargetId_whenUpsertCreatesNewAbstractUser() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractUserMapper.selectByTypeAndExternalId(TENANT_ID, 0, "u1")).thenReturn(null);
        // 模拟 mapper.insert 在传入实体上设置 id（MyBatis-Flex 行为）
        when(abstractUserMapper.insert(any(AbstractUser.class))).thenAnswer(inv -> {
            AbstractUser u = inv.getArgument(0);
            u.setId(8888L);
            return 1;
        });

        SyncResultResp resp = service.sync(TENANT_ID, upsertReq(), httpRequest);

        assertThat(resp.applied()).isTrue();
        verify(syncMetadataDomainService).backfillTargetId(
                eq(TENANT_ID), eq("ABSTRACT_USER"), eq(SOURCE_SERVICE),
                anyString(), anyString(), eq(8888L));
    }

    // ------------------------------------------------------------------
    // Q-095（T-ACCESS-171）：同步通道删除外部主体接入统一投影清理
    // ------------------------------------------------------------------

    private void stubDeletableSubject(long subjectId) {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        AbstractUser existing = new AbstractUser();
        existing.setId(subjectId);
        when(abstractUserMapper.selectByTypeAndExternalId(TENANT_ID, 0, "u1")).thenReturn(existing);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
    }

    @Test
    void deleteTakesResourceLockRightBeforeTheFirstWriteThenRunsUnifiedProjectionCleanup() {
        stubDeletableSubject(5100L);
        UserRole binding = new UserRole();
        binding.setId(77L);
        when(subjects.selectValidUserRolesByUserIds(TENANT_ID, java.util.Set.of(5100L)))
                .thenReturn(java.util.List.of(binding));
        AbstractUserSyncReq req = new AbstractUserSyncReq("DELETE", "USER", "u1",
                null, null, null,
                SOURCE_SERVICE, "user", "u1",
                new SyncVersionRef(OCCURRED_AT, 1L));

        SyncResultResp resp = service.sync(TENANT_ID, req, httpRequest);

        assertThat(resp.applied()).isTrue();
        // 锁序：主体事务锁（入口）-> RESOURCE_ENTITY（删除前、首个写入之前）-> 主体行 -> user_role 绑定行
        // -> 统一投影清理，与经管理入口删除外部主体同序
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(subjects, locks, abstractUserMapper, projectionCleanup);
        order.verify(subjects).lockUserWrites(TENANT_ID);
        order.verify(abstractUserMapper).selectByTypeAndExternalId(TENANT_ID, 0, "u1");
        order.verify(locks).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(abstractUserMapper).softDeleteBatch(eq(TENANT_ID), eq(java.util.List.of(5100L)), any());
        order.verify(subjects).softDeleteUserRolesBatch(eq(TENANT_ID), eq(java.util.List.of(77L)), any());
        order.verify(projectionCleanup).cleanupSubjectUserProjections(TENANT_ID, java.util.Set.of(5100L));
    }

    @Test
    void fullSyncDriftDeletionRunsUnifiedCleanupForMissingSubjects() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractUserMapper.insert(any(AbstractUser.class))).thenAnswer(inv -> {
            ((AbstractUser) inv.getArgument(0)).setId(6000L);
            return 1;
        });
        // scope 内 u1 保留、u2 缺失（target 5101）
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata kept =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        kept.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(
                cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.abstractUserBusinessKey("USER", "u1")));
        kept.setTargetStatus("ACTIVE");
        kept.setTargetId(6000L);
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata missing =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        missing.setBusinessKeyHash("missing-u2");
        missing.setTargetStatus("ACTIVE");
        missing.setTargetId(5101L);
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_USER"), eq(SOURCE_SERVICE), anyString()))
                .thenReturn(java.util.List.of(kept, missing));
        var items = java.util.List.of(new cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncItem(
                "u1", "User One", Boolean.TRUE, null, null, null, new SyncVersionRef(OCCURRED_AT, 2L)));

        SyncResultResp resp = service.fullSync(TENANT_ID, new cn.ac.fage.accessmesh.access.sync.dto.AbstractUserFullSyncReq(
                new cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncScope(SOURCE_SERVICE, "USER"), items), httpRequest);

        assertThat(resp.detail().deactivatedCount()).isEqualTo(1);
        verify(locks).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        verify(abstractUserMapper).softDeleteBatch(eq(TENANT_ID), eq(java.util.List.of(5101L)), any());
        verify(projectionCleanup).cleanupSubjectUserProjections(TENANT_ID, java.util.Set.of(5101L));
    }

    @Test
    void upsertTakesNoResourceLockAndRunsNoCleanup() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractUserMapper.selectByTypeAndExternalId(TENANT_ID, 0, "u1")).thenReturn(null);
        lenient().when(abstractUserMapper.insert(any(AbstractUser.class))).thenReturn(1);

        service.sync(TENANT_ID, upsertReq(), httpRequest);

        // 不删除的同步只持主体事务锁：RESOURCE_ENTITY 锁只在删除路径取，不与授权写入口互斥
        verify(subjects).lockUserWrites(TENANT_ID);
        org.mockito.Mockito.verifyNoInteractions(locks, projectionCleanup);
    }

    @Test
    void staleDeleteTakesNoResourceLock() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.STALE);
        AbstractUserSyncReq req = new AbstractUserSyncReq("DELETE", "USER", "u1",
                null, null, null,
                SOURCE_SERVICE, "user", "u1",
                new SyncVersionRef(OCCURRED_AT, 1L));

        SyncResultResp resp = service.sync(TENANT_ID, req, httpRequest);

        // 旧版本被挡在版本比较处，没有走到删除：不取 RESOURCE_ENTITY 锁
        assertThat(resp.stale()).isTrue();
        org.mockito.Mockito.verifyNoInteractions(locks, projectionCleanup);
        org.mockito.Mockito.verify(abstractUserMapper, org.mockito.Mockito.never())
                .softDeleteBatch(any(), any(), any());
    }

    @Test
    void fullSyncWithNothingToDeactivateTakesNoResourceLock() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        AbstractUser existing = new AbstractUser();
        existing.setId(6000L);
        when(abstractUserMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(0), any())).thenReturn(java.util.List.of(existing));
        // scope 内只有在册的 u1：没有缺失项，全量同步不删除任何主体
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata kept =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        kept.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(
                cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.abstractUserBusinessKey("USER", "u1")));
        kept.setTargetStatus("ACTIVE");
        kept.setTargetId(6000L);
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_USER"), eq(SOURCE_SERVICE), anyString()))
                .thenReturn(java.util.List.of(kept));
        var items = java.util.List.of(new cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncItem(
                "u1", "User One", Boolean.TRUE, null, null, null, new SyncVersionRef(OCCURRED_AT, 2L)));

        SyncResultResp resp = service.fullSync(TENANT_ID, new cn.ac.fage.accessmesh.access.sync.dto.AbstractUserFullSyncReq(
                new cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncScope(SOURCE_SERVICE, "USER"), items), httpRequest);

        assertThat(resp.detail().deactivatedCount()).isZero();
        org.mockito.Mockito.verifyNoInteractions(locks, projectionCleanup);
    }

    @Test
    void shouldMarkUserInvalidationOnSyncDisable() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "user_type", "USER")).thenReturn(0);
        AbstractUser existing = new AbstractUser();
        existing.setId(5100L);
        existing.setEnabled(Boolean.TRUE);
        when(abstractUserMapper.selectByTypeAndExternalId(TENANT_ID, 0, "u1")).thenReturn(existing);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_USER"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), anyLong()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        AbstractUserSyncReq disableReq = new AbstractUserSyncReq("DISABLE", "USER", "u1",
                null, null, null,
                SOURCE_SERVICE, "user", "u1",
                new SyncVersionRef(OCCURRED_AT, 1L));

        cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.bindIfAbsent();
        try {
            SyncResultResp resp = service.sync(TENANT_ID, disableReq, httpRequest);
            assertThat(resp.applied()).isTrue();
            assertThat(cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.snapshot().userIds())
                    .containsExactly(5100L);
        } finally {
            cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.clear();
        }
    }
}
