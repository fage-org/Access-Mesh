package cn.ac.fage.accessmesh.access.role.service.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadataDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.sync.SyncAuthVerifier;
import cn.ac.fage.accessmesh.access.sync.SyncResultBuilder;
import cn.ac.fage.accessmesh.access.sync.guard.SyncTypeGuard;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AbstractRoleSyncAppServiceImpl} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AbstractRoleSyncAppServiceTest {
    @Mock private cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService tenantAdminContinuity;

    /**
     * T-PERM-124：预置角色类型在入口拒绝后，角色同步只处理自定义类型；最后管理员守卫与类型所有者守卫
     * 保留为纵深防御（同步路径上没有能触发它们的请求）。下列守卫用例以自定义类型样例配合守卫 mock，
     * 锁定「守卫命中时先于版本推进与事实写入拒绝」的接线。
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"DISABLE", "DELETE", "UPSERT"})
    void shouldRejectProtectedRoleLossBeforeConsumingVersion(String operation) {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        AbstractRole existing = role(123L, null);
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "team-admin")).thenReturn(existing);
        when(tenantAdminContinuity.isProtectedRole(isNull(), eq(123L))).thenReturn(true);
        var req = new AbstractRoleSyncReq(operation, "TEAM_ROLE", "team-admin", null, null, null,
            "ROOT", 0, null, null, SOURCE_SERVICE, "role", "123", new SyncVersionRef(OCCURRED_AT, 1L));
        var result = service.sync(TENANT_ID, req, httpRequest);
        assertThat(result.retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(result.reason()).contains("TENANT_LAST_ADMIN");
        verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(anyLong(), anyString(),
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any());
        verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any(AbstractRole.class));
    }

    @Test
    void shouldRejectProtectedRoleFullSyncDisableWithoutConsumingItemVersion() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        AbstractRole existing = role(123L, null);
        existing.setExternalId("team-admin");
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
            .thenReturn(java.util.List.of(existing));
        when(tenantAdminContinuity.isProtectedRole(isNull(), eq(123L))).thenReturn(true);
        var item = new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem("team-admin", null,
            null, null, 0, null, null, null, null, new SyncVersionRef(OCCURRED_AT, 1L));
        var result = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(item)), httpRequest);
        assertThat(result.detail().failedCount()).isEqualTo(1);
        assertThat(result.detail().itemResults().get(0).reason()).contains("TENANT_LAST_ADMIN");
        verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(anyLong(), anyString(),
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any(), any());
        verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any(AbstractRole.class));
    }

    @Test
    void shouldRejectProtectedRoleFullSyncMissingDeletionBeforeMetadataChange() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        var metadata = new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        metadata.setBusinessKeyHash("missing-protected-role");
        metadata.setTargetId(123L);
        metadata.setTargetStatus("ACTIVE");
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_ROLE"), eq(SOURCE_SERVICE), anyString()))
            .thenReturn(java.util.List.of(metadata));
        when(tenantAdminContinuity.isProtectedRole(isNull(), eq(123L))).thenReturn(true);
        var result = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of()), httpRequest);
        assertThat(result.retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(result.reason()).contains("TENANT_LAST_ADMIN");
        verify(syncMetadataDomainService, org.mockito.Mockito.never()).markStatus(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
        verify(abstractRoleMapper, org.mockito.Mockito.never()).softDeleteBatch(anyLong(), any(), any());
    }

    private static final Long TENANT_ID = 1L;
    private static final String SOURCE_SERVICE = "example-service";
    private static final LocalDateTime OCCURRED_AT = LocalDateTime.of(2026, 1, 1, 0, 0);

    @Mock
    private SyncMetadataDomainService syncMetadataDomainService;
    @Mock
    private TypeResolutionService typeResolutionService;
    @Mock
    private AbstractRoleMapper abstractRoleMapper;
    @Mock
    private HttpServletRequest httpRequest;
    @Mock
    private SyncTypeGuard syncTypeGuard;
    @Mock
    private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;
    @Mock
    private TreeWriteLockSupport treeWriteLockSupport;
    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        AccessRequestContext.clear();
    }

    private AbstractRoleSyncAppServiceImpl service;

    @Mock
    private cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService grantOriginDomainService;

    @Mock
    private cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService projectionCleanup;

    @BeforeEach
    void setUp() {
        service = new AbstractRoleSyncAppServiceImpl(syncMetadataDomainService,
                typeResolutionService, abstractRoleMapper, JsonMapper.builder().configureForJackson2().build(),
                new cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionGuard(), syncTypeGuard,
                subjectDomainService, treeWriteLockSupport,
                grantOriginDomainService, tenantAdminContinuity, projectionCleanup);
        org.mockito.Mockito.lenient().when(syncTypeGuard.validate(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        // 版本预判领域判定的 mock 默认：无现存元数据（Map 空取 null）= 新版本放行；
        // 「有现存元数据 = 旧版本」由 stubNewerExistingMetadata 窄化覆盖（真实比较逻辑
        // 由 SyncMetadataDomainServiceImplTest 覆盖）
        org.mockito.Mockito.lenient().when(syncMetadataDomainService.isNewerVersion(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
    }

    /**
     * UPSERT 请求，无 parent。
     */
    private AbstractRoleSyncReq upsertReqNoParent() {
        return new AbstractRoleSyncReq("UPSERT", "TEAM_ROLE", "org-100",
                "Org 100", null, null, "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "org", "100",
                new SyncVersionRef(OCCURRED_AT, 1L));
    }

    /**
     * UPSERT 请求，带 parent。
     */
    private AbstractRoleSyncReq upsertReqWithParent() {
        return new AbstractRoleSyncReq("UPSERT", "TEAM_ROLE", "org-200",
                "Org 200", "TEAM_ROLE", "org-100", "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "org", "200",
                new SyncVersionRef(OCCURRED_AT, 1L));
    }

    private void mockHeaderMatch() {
        AccessRequestContext.bind(RequestContext.service(TENANT_ID, SOURCE_SERVICE));
    }

    @Test
    void shouldReturnApplied_whenUpsertNewVersion() {
        // 树写锁先于任何树结构校验（T-PERM-044）：外部同步与 moveRole 共持同把锁
        org.mockito.Mockito.clearInvocations(treeWriteLockSupport);
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "org-100")).thenReturn(null);
        lenient().when(abstractRoleMapper.insert(any(AbstractRole.class))).thenReturn(1);

        SyncResultResp resp = service.sync(TENANT_ID, upsertReqNoParent(), httpRequest);

        assertThat(resp.accepted()).isTrue();
        assertThat(resp.applied()).isTrue();
        assertThat(resp.stale()).isFalse();
        assertThat(resp.retryClass()).isNull();
        org.mockito.Mockito.verify(treeWriteLockSupport).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
    }

    @Test
    void shouldReturnStale_whenVersionStale() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        stubNewerExistingMetadata("org-100");

        SyncResultResp resp = service.sync(TENANT_ID, upsertReqNoParent(), httpRequest);

        assertThat(resp.accepted()).isTrue();
        assertThat(resp.applied()).isFalse();
        assertThat(resp.stale()).isTrue();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_STALE_VERSION);
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 评审修复：旧版本事件无条件按 STALE 钝化（契约：成功 no-op，调度器置 SUCCESS）——
     * 携带非法父边（parent=自身成环）的旧事件不再误报 ROLE_PARENT_INVALID 失败。 */
    @Test
    void shouldReturnStaleForOldCyclicEventInsteadOfFailure() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        stubNewerExistingMetadata("org-200");

        AbstractRoleSyncReq req = new AbstractRoleSyncReq("UPSERT", "TEAM_ROLE", "org-200",
                "Org 200", "TEAM_ROLE", "org-200", "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "org", "200",
                new SyncVersionRef(OCCURRED_AT, 1L));
        SyncResultResp resp = service.sync(TENANT_ID, req, httpRequest);

        assertThat(resp.accepted()).isTrue();
        assertThat(resp.stale()).isTrue();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_STALE_VERSION);
        org.mockito.Mockito.verifyNoInteractions(abstractRoleMapper);
    }

    @Test
    void shouldReturnDependencyMissing_whenParentRoleNotFound() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(typeResolutionService.resolveRoleId(TENANT_ID, "TEAM_ROLE", "org-100", null)).thenReturn(null);

        SyncResultResp resp = service.sync(TENANT_ID, upsertReqWithParent(), httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.applied()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_DEPENDENCY_MISSING);
        assertThat(resp.reason()).contains("PARENT_ROLE_NOT_FOUND");
    }

    @Test
    void shouldRejectReservedOrgRoleType() {
        mockHeaderMatch();
        AbstractRoleSyncReq req = new AbstractRoleSyncReq("UPSERT", "ORG", "org-100",
                "Org 100", null, null, "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "org", "100",
                new SyncVersionRef(OCCURRED_AT, 1L));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.sync(TENANT_ID, req, httpRequest))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class);
    }

    // ===== T-PERM-124：角色同步只接受自定义角色类型 =====

    private static final cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode PRESET_REJECT_CODE =
            cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ROLE_TYPE_MISMATCH;

    /** 预置类型在入口拒绝（先于服务-类型白名单）：白名单声明也不生效，不碰版本与角色表。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PERSONAL", "BASIC_ROLE"})
    void shouldRejectPresetRoleTypeOnSyncEvenWhenWhitelisted(String roleTypeCode) {
        mockHeaderMatch();
        AbstractRoleSyncReq req = new AbstractRoleSyncReq("UPSERT", roleTypeCode, "ext-1",
                "Ext 1", null, null, "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "role", "1",
                new SyncVersionRef(OCCURRED_AT, 1L));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.sync(TENANT_ID, req, httpRequest))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(PRESET_REJECT_CODE.getCode());
        org.mockito.Mockito.verifyNoInteractions(syncTypeGuard);
        org.mockito.Mockito.verifyNoInteractions(syncMetadataDomainService);
        org.mockito.Mockito.verifyNoInteractions(abstractRoleMapper);
    }

    /** full-sync 的 scope 角色类型为预置类型时整单拒绝，白名单声明也不生效。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PERSONAL", "BASIC_ROLE"})
    void shouldRejectPresetRoleTypeOnFullSyncEvenWhenWhitelisted(String roleTypeCode) {
        mockHeaderMatch();
        cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleFullSyncReq req =
                new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleFullSyncReq(
                        new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncScope(
                                SOURCE_SERVICE, roleTypeCode, "ROOT"),
                        java.util.List.of(new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem(
                                "ext-1", "Ext 1", null, null, 1, 0, null,
                                "role", "1", new SyncVersionRef(OCCURRED_AT, 1L))));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.fullSync(TENANT_ID, req, httpRequest))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(PRESET_REJECT_CODE.getCode());
        org.mockito.Mockito.verifyNoInteractions(syncTypeGuard);
        org.mockito.Mockito.verifyNoInteractions(syncMetadataDomainService);
        org.mockito.Mockito.verifyNoInteractions(abstractRoleMapper);
    }

    /**
     * 父角色类型须与角色自身类型一致（跨类型父边收紧，对齐资源同步 T-PERM-068）：显式异类型按
     * NON_RETRYABLE/PARENT_TYPE_MISMATCH 返回，先于父解析不查库、不推进版本、不写角色。
     * 父解析桩放行——旧实现会解析到父角色并落库，拒绝只能来自类型比对。
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"BASIC_ROLE", "ORG", "OTHER_TEAM"})
    void shouldRejectMismatchedParentRoleTypeOnSync(String parentRoleTypeCode) {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        lenient().when(typeResolutionService.resolveRoleId(TENANT_ID, parentRoleTypeCode, "parent-1", null))
                .thenReturn(9L);
        AbstractRoleSyncReq req = new AbstractRoleSyncReq("UPSERT", "TEAM_ROLE", "ext-1",
                "Ext 1", parentRoleTypeCode, "parent-1", "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "role", "1",
                new SyncVersionRef(OCCURRED_AT, 1L));

        SyncResultResp resp = service.sync(TENANT_ID, req, httpRequest);

        assertThat(resp.applied()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(resp.reason()).isEqualTo("PARENT_TYPE_MISMATCH: " + parentRoleTypeCode + ":parent-1");
        verify(typeResolutionService, org.mockito.Mockito.never()).resolveRoleId(any(), any(), any(), any());
        verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(abstractRoleMapper);
    }

    /**
     * full-sync 条目显式异类型父边时逐项 NON_RETRYABLE/PARENT_TYPE_MISMATCH（对齐资源同步 T-PERM-068）：
     * 该项不推进版本、不写角色，同批的同类型父边项与无父项照常应用。异类型父解析桩放行——
     * 旧实现会把该项挂到异类型父下。
     */
    @Test
    void shouldRejectMismatchedParentRoleTypeOnFullSync() {
        mockHeaderMatch();
        AbstractRole parent = role(7L, null);
        parent.setExternalId("ext-1");
        stubFullSyncBase(java.util.List.of(parent), java.util.Map.of("ext-1", 7L));
        lenient().when(typeResolutionService.batchResolveRoleIds(eq(TENANT_ID), eq("BASIC_ROLE"), any(), isNull()))
                .thenReturn(java.util.Map.of("ext-1", 99L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("ext-1", null, null, 1L),
                item("ext-2", "TEAM_ROLE", "ext-1", 2L),
                item("ext-3", "BASIC_ROLE", "ext-1", 3L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(2);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(2).retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(resp.detail().itemResults().get(2).reason()).isEqualTo("PARENT_TYPE_MISMATCH: BASIC_ROLE:ext-1");
        // 既有项更新一次、同类型父边的新项插入一次；跨类型父边的新项不落库
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1)).update(any(AbstractRole.class));
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1)).insert(any(AbstractRole.class));
    }

    /** T-PERM-022 评审收口：sync 通道 parent 环路防护——parent 指向角色自身时 nonRetryable 拒绝，
     * 不落事实变更也不推进同步版本（判环先于 applyVersion，上游修正后同版本重试不被判 STALE）。 */
    @Test
    void shouldRejectSyncWhenParentIsRoleItself() {
        mockHeaderMatch();
        AbstractRole existing = new AbstractRole();
        existing.setId(7L);
        existing.setTenantId(TENANT_ID);
        existing.setRoleType(2);
        existing.setExternalId("org-200");
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(typeResolutionService.resolveRoleId(TENANT_ID, "TEAM_ROLE", "org-200", null)).thenReturn(7L);
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "org-200")).thenReturn(existing);

        AbstractRoleSyncReq req = new AbstractRoleSyncReq("UPSERT", "TEAM_ROLE", "org-200",
                "Org 200", "TEAM_ROLE", "org-200", "ROOT",
                1, 0, null,
                SOURCE_SERVICE, "org", "200",
                new SyncVersionRef(OCCURRED_AT, 1L));
        SyncResultResp resp = service.sync(TENANT_ID, req, httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(resp.reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any(AbstractRole.class));
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** T-PERM-022 评审收口：full-sync 通道 parent 环路防护——parent 为目标角色子孙（库内既有
     * 关系构成回边）时该项 nonRetryable 拒绝；写入前逐项判定（当前生效图 = 库内关系 + 本事务
     * 已应用项的边），先于 applyVersion 不推进版本。 */
    @Test
    void shouldRejectFullSyncItemWhenParentIsDescendant() {
        mockHeaderMatch();
        AbstractRole existing = role(7L, null);
        existing.setExternalId("org-200");
        AbstractRole child = role(8L, 7L);
        child.setExternalId("org-300");
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
                .thenReturn(java.util.List.of(existing));
        when(typeResolutionService.batchResolveRoleIds(eq(TENANT_ID), eq("TEAM_ROLE"), any(), isNull()))
                .thenReturn(java.util.Map.of("org-300", 8L));
        when(abstractRoleMapper.selectValidRoleTree(TENANT_ID, false))
                .thenReturn(java.util.List.of(existing, child));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-200", "TEAM_ROLE", "org-300", 1L))), httpRequest);

        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(0).retryClass())
                .isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(resp.detail().itemResults().get(0).reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any(AbstractRole.class));
        // 版本未推进：applyVersion 从未被调用（尾部差异校准 listScopeForFullSync 属正常只读交互）
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 评审修复：同一批次两条边共同成环（A→B + B→A）——逐项判定下先应用的安全边落库、
     * 后到闭合环的边拒绝（旧批次预判图实现按库内关系判定双双通过、落下确定性环）。 */
    @Test
    void shouldRejectOnlyCycleClosingItemInTwoNodeBatchCycle() {
        mockHeaderMatch();
        AbstractRole a = role(7L, null);
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        stubFullSyncBase(java.util.List.of(a, b), java.util.Map.of("org-a", 7L, "org-b", 8L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-a", "TEAM_ROLE", "org-b", 1L),
                item("org-b", "TEAM_ROLE", "org-a", 2L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(1);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(1).reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1)).update(any(AbstractRole.class));
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.times(1)).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 评审修复：同一批次三条边成环（A→B + B→C + C→A，三节点）——仅闭合环的末项拒绝。 */
    @Test
    void shouldRejectOnlyCycleClosingItemInThreeNodeBatchCycle() {
        mockHeaderMatch();
        AbstractRole a = role(7L, null);
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        AbstractRole c = role(9L, null);
        c.setExternalId("org-c");
        stubFullSyncBase(java.util.List.of(a, b, c),
                java.util.Map.of("org-a", 7L, "org-b", 8L, "org-c", 9L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-a", "TEAM_ROLE", "org-b", 1L),
                item("org-b", "TEAM_ROLE", "org-c", 2L),
                item("org-c", "TEAM_ROLE", "org-a", 3L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(2);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(2).reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(2)).update(any(AbstractRole.class));
    }

    /** 评审修复：STALE 项不落边保持库内旧边——A→C(STALE) 旧边 A→B 保留，B→A(APPLIED)
     * 对「旧边 + 新边」组合成环须拒绝（旧批次预判图按批内边判定通过、落下 A↔B 环）。 */
    @Test
    void shouldRejectAppliedItemWhenStaleSiblingKeepsOldEdgeFormingCycle() {
        mockHeaderMatch();
        AbstractRole a = role(7L, 8L); // 库内既有 A→B
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
                .thenReturn(java.util.List.of(a, b));
        when(typeResolutionService.batchResolveRoleIds(eq(TENANT_ID), eq("TEAM_ROLE"), any(), isNull()))
                .thenReturn(java.util.Map.of("org-c", 9L, "org-a", 7L));
        when(abstractRoleMapper.selectValidRoleTree(TENANT_ID, false))
                .thenReturn(java.util.List.of(a, b));
        // A 的项 STALE（不落边、保留旧边 A→B）；B 的项走完整链路后判环
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"), eq(SOURCE_SERVICE),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                eq(businessKey("org-a")),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.STALE);

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-a", "TEAM_ROLE", "org-c", 1L),
                item("org-b", "TEAM_ROLE", "org-a", 2L))), httpRequest);

        assertThat(resp.detail().staleCount()).isEqualTo(1);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().appliedCount()).isZero();
        assertThat(resp.detail().itemResults().get(1).reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any(AbstractRole.class));
    }

    /** 评审修复：指向环的前缀安全项放行——X→A、A→B、B→A 中仅 B 被拒（旧实现把前缀
     * 上溯路径上的 X 一并误拒）。 */
    @Test
    void shouldAllowPrefixItemPointingToRejectedCycle() {
        mockHeaderMatch();
        AbstractRole x = role(10L, null);
        x.setExternalId("org-x");
        AbstractRole a = role(7L, null);
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        stubFullSyncBase(java.util.List.of(x, a, b),
                java.util.Map.of("org-a", 7L, "org-b", 8L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-x", "TEAM_ROLE", "org-a", 1L),
                item("org-a", "TEAM_ROLE", "org-b", 2L),
                item("org-b", "TEAM_ROLE", "org-a", 3L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(2);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(0).applied()).isTrue();
        assertThat(resp.detail().itemResults().get(1).applied()).isTrue();
        assertThat(resp.detail().itemResults().get(2).reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(2)).update(any(AbstractRole.class));
    }

    /** 评审修复（用户决策对齐 user-role 先例）：同批重复 businessKey 的后续项写入前拒绝。 */
    @Test
    void shouldRejectDuplicateBusinessKeyItems() {
        mockHeaderMatch();
        AbstractRole a = role(7L, null);
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        stubFullSyncBase(java.util.List.of(a, b), java.util.Map.of("org-b", 8L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-a", "TEAM_ROLE", "org-b", 1L),
                item("org-a", "TEAM_ROLE", "org-a", 2L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(1);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(1).reason()).isEqualTo("DUPLICATE_BUSINESS_KEY");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1)).update(any(AbstractRole.class));
    }

    /** 评审修复（契约 §6.2.2.4 既有规则落地）：item 省略 parentRoleTypeCode 时缺省 =
     * scope.roleTypeCode——父解析、判环与写入均按缺省类型走，不再静默丢弃父关系。 */
    @Test
    void shouldDefaultParentTypeToScopeTypeWhenOmitted() {
        mockHeaderMatch();
        AbstractRole a = role(7L, null);
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        stubFullSyncBase(java.util.List.of(a, b), java.util.Map.of("org-b", 8L));

        cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem omittedType =
                new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem(
                        "org-a", "A", null, "org-b", 1, 0, null, "org", "a",
                        new SyncVersionRef(OCCURRED_AT, 1L));
        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(omittedType)), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(1);
        // 父解析按缺省类型（scope 的 BASIC_ROLE）分桶
        verify(typeResolutionService).batchResolveRoleIds(eq(TENANT_ID), eq("TEAM_ROLE"), any(), isNull());
    }

    /** 评审修复：内存图镜像写入语义——已有角色名称-only 更新（未携带父字段）不改库内父，
     * 图须保留旧边，其后 B→A 对真实 A→B 边判环拒绝（旧实现图被误置 null 致漏判落环）。 */
    @Test
    void shouldKeepOldGraphEdgeWhenNameOnlyUpdatePrecedesCycleClose() {
        mockHeaderMatch();
        AbstractRole a = role(7L, 8L); // 库内既有 A→B
        a.setExternalId("org-a");
        AbstractRole b = role(8L, null);
        b.setExternalId("org-b");
        stubFullSyncBase(java.util.List.of(a, b), java.util.Map.of("org-a", 7L));

        cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem nameOnly =
                new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem(
                        "org-a", "A2", null, null, 1, 0, null, "org", "a",
                        new SyncVersionRef(OCCURRED_AT, 1L));
        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                nameOnly, item("org-b", "TEAM_ROLE", "org-a", 2L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(1);
        assertThat(resp.detail().failedCount()).isEqualTo(1);
        assertThat(resp.detail().itemResults().get(1).reason()).contains("ROLE_PARENT_INVALID");
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1)).update(any(AbstractRole.class));
    }

    /** 评审修复：full-sync 旧版本环路项保持 STALE 语义（成功 no-op、调度器置 SUCCESS），
     * 不再计入 failed 触发顶层 RETRYABLE（旧实现在版本比较前判环报 ROLE_PARENT_INVALID）。 */
    @Test
    void shouldClassifyOldCyclicItemAsStale() {
        mockHeaderMatch();
        AbstractRole a = role(7L, null);
        a.setExternalId("org-a");
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
                .thenReturn(java.util.List.of(a));
        when(typeResolutionService.batchResolveRoleIds(eq(TENANT_ID), eq("TEAM_ROLE"), any(), isNull()))
                .thenReturn(java.util.Map.of("org-a", 7L));
        stubNewerExistingMetadata("org-a");

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of(
                item("org-a", "TEAM_ROLE", "org-a", 1L))), httpRequest);

        assertThat(resp.detail().staleCount()).isEqualTo(1);
        assertThat(resp.detail().failedCount()).isZero();
        assertThat(resp.detail().itemResults().get(0).stale()).isTrue();
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any(AbstractRole.class));
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 测试夹具：BASIC_ROLE(roleType=2) 角色行 */
    private AbstractRole role(Long id, Long parentId) {
        AbstractRole r = new AbstractRole();
        r.setId(id);
        r.setTenantId(TENANT_ID);
        r.setRoleType(2);
        r.setParentId(parentId);
        r.setStatus(1);
        return r;
    }

    /** 测试夹具：带父的 full-sync item */
    private cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem item(
            String externalId, String parentTypeCode, String parentExternalId, long seq) {
        return new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem(
                externalId, externalId, parentTypeCode, parentExternalId, 1, 0, null,
                "org", externalId, new SyncVersionRef(OCCURRED_AT, seq));
    }

    /** 测试夹具：full-sync 请求 */
    private cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleFullSyncReq fullSyncReq(
            java.util.List<cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem> items) {
        return new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleFullSyncReq(
                new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncScope(
                        SOURCE_SERVICE, "TEAM_ROLE", "ROOT"), items);
    }

    /** 测试夹具：full-sync 公共桩（类型解析/存量预载/父解析/内存图/版本 APPLIED） */
    private void stubFullSyncBase(java.util.List<AbstractRole> existingRoles,
                                  java.util.Map<String, Long> parentIds) {
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
                .thenReturn(existingRoles);
        when(typeResolutionService.batchResolveRoleIds(eq(TENANT_ID), eq("TEAM_ROLE"), any(), isNull()))
                .thenReturn(parentIds);
        when(abstractRoleMapper.selectValidRoleTree(TENANT_ID, false)).thenReturn(existingRoles);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"), eq(SOURCE_SERVICE),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
    }

    /** 测试夹具：角色业务键（与实现 SyncKeyCodecUtil 同构） */
    private String businessKey(String externalId) {
        return cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil
                .abstractRoleBusinessKey("TEAM_ROLE", externalId);
    }

    /** 测试夹具：预载「现存版本严格更新」的元数据（使该角色的事件按 STALE 钝化） */
    private void stubNewerExistingMetadata(String externalId) {
        String hash = cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil
                .sha256Hex(businessKey(externalId));
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata meta =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        meta.setBusinessKeyHash(hash);
        meta.setLastSyncOccurredAt(OCCURRED_AT.plusSeconds(1));
        meta.setLastSyncSequenceNo(999L);
        when(syncMetadataDomainService.mapByBusinessKeyHash(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anySet()))
                .thenReturn(java.util.Map.of(hash, meta));
        when(syncMetadataDomainService.isNewerVersion(
                org.mockito.ArgumentMatchers.<cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata>argThat(
                        m -> m != null),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(false);
    }

    @Test
    void shouldReturnSecurityDenied_whenSourceServiceMismatch() {
        AccessRequestContext.bind(RequestContext.service(TENANT_ID, "other-service"));

        SyncResultResp resp = service.sync(TENANT_ID, upsertReqNoParent(), httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.applied()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_SECURITY_DENIED);
    }

    @Test
    void shouldBackfillTargetId_whenUpsertCreatesNewAbstractRole() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "org-100")).thenReturn(null);
        // 模拟 mapper.insert 设置 id
        when(abstractRoleMapper.insert(any(AbstractRole.class))).thenAnswer(inv -> {
            AbstractRole r = inv.getArgument(0);
            r.setId(9999L);
            return 1;
        });

        SyncResultResp resp = service.sync(TENANT_ID, upsertReqNoParent(), httpRequest);

        assertThat(resp.applied()).isTrue();
        verify(syncMetadataDomainService).backfillTargetId(
                eq(TENANT_ID), eq("ABSTRACT_ROLE"), eq(SOURCE_SERVICE),
                anyString(), anyString(), eq(9999L));
    }

    // ===== T-ACCESS-171：同步删除经统一投影清理（与管理面删除外部角色同一业务结果） =====

    /** 同步 DELETE：角色行软删，取 RESOURCE_ENTITY 锁后经统一投影清理回收绑定、授权与投影行。 */
    @Test
    void deleteTakesResourceLockRightBeforeCleanupThenRunsUnifiedProjectionCleanup() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        AbstractRole existing = role(123L, null);
        existing.setExternalId("pm-admin");
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "pm-admin")).thenReturn(existing);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        AbstractRoleSyncReq deleteReq = new AbstractRoleSyncReq("DELETE", "TEAM_ROLE", "pm-admin",
                null, null, null, "ROOT", null, null, null,
                SOURCE_SERVICE, "x", "1", new SyncVersionRef(OCCURRED_AT, 1L));

        SyncResultResp resp = service.sync(TENANT_ID, deleteReq, httpRequest);

        assertThat(resp.applied()).isTrue();
        verify(abstractRoleMapper).softDeleteBatch(eq(TENANT_ID), eq(java.util.List.of(123L)), any());
        // 锁序：ABSTRACT_ROLE 树写锁与主体事务锁（入口）-> RESOURCE_ENTITY -> 统一投影清理，
        // 清理内的首个读取（受影响用户、投影行）在锁内
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(treeWriteLockSupport, projectionCleanup);
        order.verify(treeWriteLockSupport).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(projectionCleanup).cleanupRoleProjections(TENANT_ID, java.util.Set.of(123L));
    }

    /** 全量同步的缺失差异校准删除：与单条 DELETE 同款，RESOURCE_ENTITY 锁内经统一投影清理。 */
    @Test
    void fullSyncDriftDeletionRunsUnifiedCleanupForMissingRoles() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        // scope 内 pm-admin 缺失（target 123）
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata md =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        md.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(businessKey("pm-admin")));
        md.setTargetId(123L);
        md.setTargetStatus("ACTIVE");
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.List.of(md));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of()), httpRequest);

        assertThat(resp.detail().deactivatedCount()).isEqualTo(1);
        verify(abstractRoleMapper).softDeleteBatch(eq(TENANT_ID), eq(java.util.List.of(123L)), any());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(treeWriteLockSupport, projectionCleanup);
        order.verify(treeWriteLockSupport).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(projectionCleanup).cleanupRoleProjections(TENANT_ID, java.util.Set.of(123L));
    }

    /** 不删除的同步只持 ABSTRACT_ROLE 树写锁与主体事务锁：RESOURCE_ENTITY 锁只在删除路径取，不与授权写入口互斥。 */
    @Test
    void upsertTakesNoResourceLockAndRunsNoCleanup() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "org-100")).thenReturn(null);
        lenient().when(abstractRoleMapper.insert(any(AbstractRole.class))).thenReturn(1);

        SyncResultResp resp = service.sync(TENANT_ID, upsertReqNoParent(), httpRequest);

        assertThat(resp.applied()).isTrue();
        verify(treeWriteLockSupport).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        org.mockito.Mockito.verifyNoMoreInteractions(treeWriteLockSupport);
        org.mockito.Mockito.verifyNoInteractions(projectionCleanup);
    }

    /** 全量同步没有缺失差异时不进入删除清理：不取 RESOURCE_ENTITY 锁、不触发统一投影清理。 */
    @Test
    void fullSyncWithNothingToDeactivateTakesNoResourceLock() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
                .thenReturn(java.util.List.of());

        SyncResultResp resp = service.fullSync(TENANT_ID,
                fullSyncReq(java.util.List.of(item("org-new", null, null, 1L))), httpRequest);

        assertThat(resp.detail().appliedCount()).isEqualTo(1);
        assertThat(resp.detail().deactivatedCount()).isZero();
        verify(treeWriteLockSupport).lockTreeWrites(TENANT_ID,
                cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        org.mockito.Mockito.verifyNoMoreInteractions(treeWriteLockSupport);
        org.mockito.Mockito.verifyNoInteractions(projectionCleanup);
    }

    /**
     * 角色同步 DELETE 有子拒绝：目标角色仍有有效子角色时按 DEPENDENCY_MISSING/CHILDREN_EXIST 拒绝——
     * 父角色被删而子角色留存会让子角色的投影父链断裂（管理面编辑报父投影缺失）。
     */
    @Test
    void shouldRejectSyncDeleteWhileChildRolesRemain() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        AbstractRole existing = role(123L, null);
        existing.setExternalId("pm-admin");
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "pm-admin")).thenReturn(existing);
        when(subjectDomainService.resolveDescendantRoleIdsBatch(TENANT_ID, java.util.Set.of(123L)))
                .thenReturn(java.util.List.of(124L));
        AbstractRoleSyncReq deleteReq = new AbstractRoleSyncReq("DELETE", "TEAM_ROLE", "pm-admin",
                null, null, null, "ROOT", null, null, null,
                SOURCE_SERVICE, "x", "1", new SyncVersionRef(OCCURRED_AT, 1L));

        SyncResultResp resp = service.sync(TENANT_ID, deleteReq, httpRequest);

        assertThat(resp.applied()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_DEPENDENCY_MISSING);
        assertThat(resp.reason()).isEqualTo("CHILDREN_EXIST");
        // 拒绝先于版本推进：不消耗同步版本（上游先删子后同版本重发即自愈）；零软删零清理
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never())
                .softDeleteBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(projectionCleanup);
    }

    // ===== T-PERM-099 拍板扩面（2026-10-03）：sync 通道类型所有者引用守卫 =====

    /** 单条 DELETE 目标被 resource_type 所有者指针引用 → 20073 拒绝，不消耗同步版本、零删除零回收。 */
    @Test
    void shouldRejectSyncDeleteWhenTargetIsGrantOriginOwner() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        AbstractRole existing = role(123L, null);
        existing.setExternalId("pm-admin");
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "pm-admin")).thenReturn(existing);
        when(grantOriginDomainService.resolveGrantOriginReferenceDetail(TENANT_ID, java.util.Set.of(123L)))
                .thenReturn("TEAM_ROLE/pm-admin <- [PROJECT]");
        AbstractRoleSyncReq deleteReq = new AbstractRoleSyncReq("DELETE", "TEAM_ROLE", "pm-admin",
                null, null, null, "ROOT", null, null, null,
                SOURCE_SERVICE, "x", "1", new SyncVersionRef(OCCURRED_AT, 1L));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.sync(TENANT_ID, deleteReq, httpRequest))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode
                        .ROLE_GRANT_ORIGIN_CONFLICT.getCode());
        // 拒绝路径不推进同步版本（对齐环路判定先例）；零软删零回收
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).applyVersion(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never())
                .softDeleteBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    /** full-sync 漂移校准删除集命中所有者 → 整单 nonRetryable，markStatus/softDelete 均未执行（两段式：无状态漂移）。 */
    @Test
    void shouldRejectFullSyncCalibrationWhenDeactivateSetHitsGrantOriginOwner() {
        mockHeaderMatch();
        // 窄桩（不走 stubFullSyncBase：本用例 item 无 parent、应用面不触发 batchResolveRoleIds/applyVersion）
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        when(abstractRoleMapper.selectByTypeAndExternalIds(eq(TENANT_ID), eq(21), any()))
                .thenReturn(java.util.List.of());
        lenient().when(abstractRoleMapper.selectValidRoleTree(TENANT_ID, false)).thenReturn(java.util.List.of());
        lenient().when(abstractRoleMapper.insert(any(AbstractRole.class))).thenReturn(1);
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata md =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        md.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(businessKey("pm-admin")));
        md.setTargetId(456L);
        md.setTargetStatus("ACTIVE");
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.List.of(md));
        when(grantOriginDomainService.resolveGrantOriginReferenceDetail(eq(TENANT_ID), eq(java.util.List.of(456L))))
                .thenReturn("TEAM_ROLE/pm-admin <- [PROJECT]");

        SyncResultResp resp = service.fullSync(TENANT_ID,
                fullSyncReq(java.util.List.of(item("other-role", null, null, 1L))), httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_NON_RETRYABLE);
        assertThat(String.valueOf(resp.reason())).contains("ROLE_GRANT_ORIGIN_CONFLICT");
        // 守卫先于任何校准写：未发生 DELETED markStatus（两段式防「元数据标 DELETED 但角色未删」
        // 漂移；item 应用的 ACTIVE markStatus 不在禁止面）、未软删
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).markStatus(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("DELETED"));
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never())
                .softDeleteBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    /** full-sync 缺失差异校准有子拒绝：缺失父角色仍有不在缺失集内的子角色 → 整单 DEPENDENCY_MISSING/CHILDREN_EXIST。 */
    @Test
    void shouldRejectFullSyncCalibrationWhenMissingParentHasSurvivingChild() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata parentMd =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        parentMd.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(businessKey("parent")));
        parentMd.setTargetId(123L);
        parentMd.setTargetStatus("ACTIVE");
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.List.of(parentMd));
        // 子角色 124 不在缺失删除集 {123} 内
        when(subjectDomainService.resolveDescendantRoleIdsBatch(TENANT_ID, java.util.Set.of(123L)))
                .thenReturn(java.util.List.of(124L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of()), httpRequest);

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_DEPENDENCY_MISSING);
        assertThat(resp.reason()).isEqualTo("CHILDREN_EXIST");
        org.mockito.Mockito.verify(syncMetadataDomainService, org.mockito.Mockito.never()).markStatus(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("DELETED"));
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.never())
                .softDeleteBatch(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(projectionCleanup);
    }

    /** full-sync 缺失差异校准：父与子同在缺失集中一起删除时放行。 */
    @Test
    void shouldAllowFullSyncCalibrationWhenParentAndChildBothMissing() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata parentMd =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        parentMd.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(businessKey("parent")));
        parentMd.setTargetId(123L);
        parentMd.setTargetStatus("ACTIVE");
        cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata childMd =
                new cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata();
        childMd.setBusinessKeyHash(cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil.sha256Hex(businessKey("child")));
        childMd.setTargetId(124L);
        childMd.setTargetStatus("ACTIVE");
        when(syncMetadataDomainService.listScopeForFullSync(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.List.of(parentMd, childMd));
        // 后代 124 同样在本次缺失删除集 {123, 124} 内 → 放行
        when(subjectDomainService.resolveDescendantRoleIdsBatch(TENANT_ID, java.util.Set.of(123L, 124L)))
                .thenReturn(java.util.List.of(124L));

        SyncResultResp resp = service.fullSync(TENANT_ID, fullSyncReq(java.util.List.of()), httpRequest);

        assertThat(resp.detail().deactivatedCount()).isEqualTo(2);
        verify(abstractRoleMapper).softDeleteBatch(eq(TENANT_ID), eq(java.util.List.of(123L, 124L)), any());
        verify(projectionCleanup).cleanupRoleProjections(TENANT_ID, java.util.Set.of(123L, 124L));
    }

    /** 角色同步 DISABLE 变更状态时登记角色失效，防止角色缓存残留。 */
    @Test
    void shouldMarkRoleInvalidationOnSyncDisable() {
        mockHeaderMatch();
        when(typeResolutionService.resolveTypeValueFromDatabase(TENANT_ID, "role_type", "TEAM_ROLE")).thenReturn(21);
        AbstractRole existing = role(123L, null);
        existing.setExternalId("pm-admin");
        existing.setStatus(1);
        when(abstractRoleMapper.selectByTypeAndExternalId(TENANT_ID, 21, "pm-admin")).thenReturn(existing);
        when(syncMetadataDomainService.applyVersion(eq(TENANT_ID), eq("ABSTRACT_ROLE"),
                eq(SOURCE_SERVICE), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), eq(OCCURRED_AT), eq(1L)))
                .thenReturn(SyncMetadataDomainService.ApplyVersionResult.APPLIED);
        AbstractRoleSyncReq disableReq = new AbstractRoleSyncReq("DISABLE", "TEAM_ROLE", "pm-admin",
                null, null, null, "ROOT", null, null, null,
                SOURCE_SERVICE, "x", "1", new SyncVersionRef(OCCURRED_AT, 1L));

        cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.bindIfAbsent();
        try {
            SyncResultResp resp = service.sync(TENANT_ID, disableReq, httpRequest);
            assertThat(resp.applied()).isTrue();
            assertThat(cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.snapshot().roleIds())
                    .containsExactly(123L);
        } finally {
            cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.clear();
        }
    }
}
