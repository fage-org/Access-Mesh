package cn.ac.fage.accessmesh.access.type.service.impl;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationUpdateReq;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationImplicationResp;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationPermissionResp;
import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationImplicationDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T-PERM-042（architecture §14.5）：操作列表读接口补类型级 OPERATION:VIEW 门禁；
 * T-PERM-028：业务键定位 + detail 门禁；
 * T-ACCESS-172：操作去位掩码——覆盖关系只经蕴含边接口维护，操作删除对全部引用面整批拒绝。
 * 全局操作概念已退役（2026-08-30 设计定案）：includeGlobalFallback 合并与
 * resourceTypeCode 缺省全局轨用例随概念一并移除。
 */
@ExtendWith(MockitoExtension.class)
class OperationAppServiceImplTest {

    private static final OperationKeyReq ROLE_VIEW = new OperationKeyReq("ROLE", "VIEW");
    private static final OperationKeyReq ROLE_DELETE = new OperationKeyReq("ROLE", "DELETE");
    private static final OperationImplicationReq REPORT_UPDATE_COVERS_VIEW =
        new OperationImplicationReq("REPORT", "UPDATE", "VIEW");

    @Mock private OperationPermissionMapper operationPermissionMapper;
    @Mock private OperationImplicationDomainService implications;
    @Mock private TypeResolutionService typeResolutionService;
    @Mock private QueryGate engine;
    @Mock private TypeDefinitionMapper typeDefinitionMapper;
    @Mock private GrantOriginDomainService grantOriginDomainService;
    @Mock private PermissionConflictDomainService conflictRules;
    @Mock private TreeWriteLockSupport treeWriteLockSupport;
    @Mock private DependencyCompilationDomainService compilation;
    @Mock private RoleResourcePermissionDomainService roleResourcePermissionDomainService;
    @Mock private AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    @Mock private ResourceApiMappingDomainService apiMappings;

    private OperationAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new OperationAppServiceImpl(operationPermissionMapper, implications, typeResolutionService, engine,
            typeDefinitionMapper, grantOriginDomainService, conflictRules, treeWriteLockSupport, compilation,
            roleResourcePermissionDomainService, autoGrantMaterializationDomainService, apiMappings);
        // 模拟 @PermissionChange 切面入口绑定累积器（owner）
        PermissionChangeContext.bindIfAbsent();
    }

    @AfterEach
    void tearDown() {
        PermissionChangeContext.clear();
    }

    // ========== 读接口：门禁、类型过滤、覆盖关系出边 ==========

    @Test
    @DisplayName("无 OPERATION:VIEW → SecurityException，不查询操作列表")
    void shouldRejectOperationListWithoutOperationViewPermission() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(false);

            assertThrows(SecurityException.class,
                () -> service.listOperations(1L, null));
        }
        verifyNoInteractions(operationPermissionMapper);
    }

    @Test
    @DisplayName("有 OPERATION:VIEW → 返回原始定义集合（按类型过滤）")
    void shouldReturnOperationListWhenViewGranted() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(operationPermissionMapper.selectByTenantAndResourceType(eq(1L), isNull()))
                .thenReturn(List.<OperationPermission>of());

            assertEquals(List.of(), service.listOperations(1L, null));
            verify(operationPermissionMapper).selectByTenantAndResourceType(eq(1L), isNull());
        }
    }

    // ========== T-PERM-040：类型过滤 fail-closed（未知类型空列表，不回退全量） ==========

    @Test
    @DisplayName("resourceTypeCode 指定但类型不存在 → 空列表，不回退全量（fail-closed）")
    void shouldReturnEmptyListForUnknownResourceType() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(typeResolutionService.resolveTypeValue(1L, "resource_type", "TYPO")).thenReturn(null);

            assertEquals(List.of(), service.listOperations(1L, "TYPO"));
            verifyNoInteractions(operationPermissionMapper);
        }
    }

    @Test
    @DisplayName("resourceTypeCode 已知 → 解析为内部值后下发 Mapper 过滤，类型码批量反解零逐项解析")
    void shouldResolveTypeAndDelegateFilterToMapper() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(typeResolutionService.resolveTypeValue(1L, "resource_type", "USER")).thenReturn(7);
            when(operationPermissionMapper.selectByTenantAndResourceType(eq(1L), eq(7)))
                .thenReturn(List.of(operation(1001L, 7, "VIEW")));
            when(typeResolutionService.batchResolveTypeCodes(1L, "resource_type", java.util.Set.of(7)))
                .thenReturn(java.util.Map.of(7, "USER"));

            List<OperationPermissionResp> resp = service.listOperations(1L, "USER");

            assertEquals(1, resp.size());
            assertEquals("USER", resp.get(0).resourceTypeCode());
            verify(operationPermissionMapper).selectByTenantAndResourceType(eq(1L), eq(7));
            // N+1 锁定：列表路径类型码走批量反解，禁止逐项 resolveTypeCode（冷缓存单查）
            verify(typeResolutionService).batchResolveTypeCodes(eq(1L), eq("resource_type"), anySet());
            verify(typeResolutionService, never()).resolveTypeCode(any(), any(), any());
        }
    }

    @Test
    @DisplayName("类型定义已软删的孤儿操作行 fail-closed 过滤——不回退逐项解析、不返回 null 类型码")
    void shouldFilterOutOrphanOperationsWhoseTypeDefinitionDeleted() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            // 全量路径：USER(7) 正常 + 类型 9 的孤儿行（批量反解不含 9——类型定义已软删）
            when(operationPermissionMapper.selectByTenantAndResourceType(eq(1L), isNull()))
                .thenReturn(List.of(operation(1001L, 7, "VIEW"), operation(1002L, 9, "ORPHAN_VIEW")));
            when(typeResolutionService.batchResolveTypeCodes(eq(1L), eq("resource_type"), anySet()))
                .thenReturn(java.util.Map.of(7, "USER"));

            List<OperationPermissionResp> resp = service.listOperations(1L, null);

            // 旧实现（缺项回退逐项解析）下：孤儿行走 resolveTypeCode 单查且返回 null 类型码——
            // 逐项解析零调用与单条结果两断言均失败
            assertEquals(1, resp.size());
            assertEquals("USER", resp.get(0).resourceTypeCode());
            verify(typeResolutionService, never()).resolveTypeCode(any(), any(), any());
        }
    }

    @Test
    @DisplayName("列表的 impliedOperationIds = 该类型蕴含边出边（只列直接覆盖，不展开传递闭包）")
    void shouldListDirectImpliedOperationsPerOperation() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            // MANAGE(13) → UPDATE(12) → VIEW(11)：MANAGE 的出边只有 UPDATE，VIEW 不会被闭包展开带入
            when(operationPermissionMapper.selectByTenantAndResourceType(1L, null)).thenReturn(List.of(
                operation(11L, 7, "VIEW"), operation(12L, 7, "UPDATE"), operation(13L, 7, "MANAGE")));
            when(typeResolutionService.batchResolveTypeCodes(eq(1L), eq("resource_type"), anySet()))
                .thenReturn(Map.of(7, "USER"));
            when(implications.selectByResourceTypes(1L, Set.of(7))).thenReturn(List.of(
                edge(500L, 7, 12L, 11L), edge(501L, 7, 13L, 12L)));

            List<OperationPermissionResp> resp = service.listOperations(1L, null);

            assertEquals(List.of(11L, 12L, 13L), resp.stream().map(OperationPermissionResp::id).toList());
            assertEquals(List.of(), resp.get(0).impliedOperationIds());
            assertEquals(List.of(11L), resp.get(1).impliedOperationIds());
            assertEquals(List.of(12L), resp.get(2).impliedOperationIds());
        }
    }

    // ========== T-PERM-028：业务键定位 + detail 门禁 ==========

    @Test
    @DisplayName("detail 无 OPERATION:VIEW → SecurityException，不查询")
    void shouldRejectOperationDetailWithoutOperationViewPermission() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(false);

            assertThrows(SecurityException.class, () -> service.getOperation(1L, ROLE_VIEW));
        }
        verifyNoInteractions(operationPermissionMapper);
    }

    @Test
    @DisplayName("detail 按业务键查询专属操作 → selectByResourceTypeAndCode")
    void shouldGetTypedOperationByBusinessKey() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(typeResolutionService.resolveTypeValue(1L, "resource_type", "ROLE")).thenReturn(5);
            when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 5, "VIEW"))
                .thenReturn(operation(11L, 5, "VIEW"));

            assertEquals("VIEW", service.getOperation(1L, ROLE_VIEW).code());
            assertEquals(List.of(), service.getOperation(1L, ROLE_VIEW).impliedOperationIds());
        }
    }

    @Test
    @DisplayName("detail 业务键查不到 → 20005 OPERATION_NOT_FOUND")
    void shouldThrowOperationNotFoundForMissingBusinessKey() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(typeResolutionService.resolveTypeValue(1L, "resource_type", "ROLE")).thenReturn(5);

            BizException ex = assertThrows(BizException.class, () -> service.getOperation(1L, ROLE_VIEW));
            assertEquals(20005, ex.getErrorCode());
        }
    }

    // ========== create：追加操作 + 自定义类型补种授权根（T-PERM-062） ==========

    @Test
    @DisplayName("向自定义 resource_type 追加操作 → 同事务向所有者补种该操作的首授行（以操作 ID 表达）")
    void shouldSeedAuthorityRootWhenAppendingOperationToCustomType() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "ORDER"))
            .thenReturn(customType(12, false));
        when(operationPermissionMapper.insert(any(OperationPermission.class))).thenAnswer(assignId(31L));
        when(grantOriginDomainService.resolveOwnerRoleId(eq(1L), any())).thenReturn(55L);

        service.createOperation(1L, "ORDER", "EXPORT", "导出订单", 100L);

        // 不钩追加操作则新操作无人能首授；种子单操作与操作行同事务
        verify(grantOriginDomainService).seedAuthorityRootGrants(eq(1L), eq(55L), eq(12),
            eq(List.of(31L)), eq(100L));
        assertEquals(Set.of(55L), PermissionChangeContext.snapshot().roleIds());
        // 评审批次 P2-1：操作创建与类型生命周期写路径共持 RESOURCE_ENTITY 树写锁
        //（锁内重读类型行——无锁时与所有者变更/类型删除交错产生不可回收种子行/漏级联）
        verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
    }

    @Test
    @DisplayName("向系统预置类型追加操作 → 不补种（内置类型转授链收窄不动，T-PERM-027 口径）")
    void shouldSkipSeedWhenAppendingOperationToSystemType() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "SERVICE"))
            .thenReturn(customType(4, true));

        OperationPermissionResp created = service.createOperation(1L, "SERVICE", "AUDIT", "审计", 100L);

        verify(grantOriginDomainService, never()).seedAuthorityRootGrants(any(), any(), any(), any(), any());
        // 新建操作默认无出边：覆盖关系只经蕴含边接口显式配置
        assertEquals(List.of(), created.impliedOperationIds());
        verify(operationPermissionMapper).insert(any(OperationPermission.class));
    }

    @Test
    @DisplayName("所有者角色解析失败 → 整单回滚（追加操作与种子同为单事务）")
    void shouldRollbackWhenOwnerUnresolvableOnOperationCreate() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "ORDER"))
            .thenReturn(customType(12, false));
        when(operationPermissionMapper.insert(any(OperationPermission.class))).thenAnswer(assignId(31L));
        when(grantOriginDomainService.resolveOwnerRoleId(eq(1L), any()))
            .thenThrow(new BizException(AccessErrorCode.ROLE_NOT_FOUND.getCode(),
                "类型授权根角色不存在"));

        assertThrows(BizException.class,
            () -> service.createOperation(1L, "ORDER", "EXPORT", "导出订单", 100L));
        verify(grantOriginDomainService, never()).seedAuthorityRootGrants(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("锁内 typeDef 为空（取锁窗口内类型被并发删除）→ 20021 fail-closed 不落库（claude 外评附带缺陷）")
    void shouldFailClosedWhenTypeDeletedBeforeLockAcquired() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);

        BizException error = assertThrows(BizException.class,
            () -> service.createOperation(1L, "ORDER", "EXPORT", "导出订单", 100L));

        assertEquals(AccessErrorCode.TYPE_CODE_NOT_FOUND.getCode(), error.getErrorCode());
        verify(operationPermissionMapper, never()).insert(any(OperationPermission.class));
        verify(grantOriginDomainService, never()).seedAuthorityRootGrants(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("操作创建使用锁内类型身份，不读取缓存类型值")
    void shouldReadTypeInsideLockWithoutConsultingCachedTypeValue() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "ORDER"))
            .thenReturn(customType(15, false));
        when(operationPermissionMapper.insert(any(OperationPermission.class))).thenAnswer(assignId(31L));
        when(grantOriginDomainService.resolveOwnerRoleId(eq(1L), any())).thenReturn(55L);

        service.createOperation(1L, "ORDER", "EXPORT", "导出订单", 100L);

        verify(operationPermissionMapper).insert(argThat(inserted -> inserted.getResourceType() == 15));
        verify(grantOriginDomainService).seedAuthorityRootGrants(eq(1L), eq(55L), eq(15),
            eq(List.of(31L)), eq(100L));
        verify(typeResolutionService, never()).resolveTypeValue(1L, "resource_type", "ORDER");
        InOrder order = inOrder(treeWriteLockSupport, typeDefinitionMapper);
        order.verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(typeDefinitionMapper).selectByTypeKeyAndCode(1L, "resource_type", "ORDER");
    }

    // ========== update：只改名称（操作以主键 ID 表达，覆盖关系不经 update 维护） ==========

    @Test
    @DisplayName("update 按业务键定位改名 + 回传该操作的蕴含边出边")
    void shouldUpdateOperationNameByBusinessKey() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "ROLE"))
            .thenReturn(customType(5, true));
        OperationPermission entity = operation(1001L, 5, "MANAGE");
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 5, "MANAGE")).thenReturn(entity);
        when(implications.selectByResourceTypes(1L, Set.of(5))).thenReturn(List.of(
            edge(9001L, 5, 1001L, 1002L), edge(9002L, 5, 1001L, 1003L)));

        OperationPermissionResp resp = service.updateOperation(1L,
            new OperationUpdateReq("ROLE", "MANAGE", "管理"), 100L);

        assertEquals("管理", resp.name());
        assertEquals(List.of(1002L, 1003L), resp.impliedOperationIds());
        verify(operationPermissionMapper).update(entity);
        verify(implications, never()).addImplication(any(), any(), any(), any());
        verify(implications, never()).removeImplication(any(), any(), any(), any());
    }

    @Test
    @DisplayName("update 省略 name → 名称保持原值（不清空）")
    void shouldKeepNameWhenUpdateOmitsIt() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "ROLE"))
            .thenReturn(customType(5, true));
        OperationPermission entity = operation(1001L, 5, "MANAGE");
        entity.setName("管理");
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 5, "MANAGE")).thenReturn(entity);

        OperationPermissionResp resp = service.updateOperation(1L,
            new OperationUpdateReq("ROLE", "MANAGE", null), 100L);

        assertEquals("管理", resp.name());
        assertEquals("管理", entity.getName());
    }

    // ========== remove：业务键解析 + 引用守卫 + 级联 ==========

    @Test
    @DisplayName("remove 按业务键锁内直查数据库批量解析，未命中键静默跳过")
    void shouldDeleteOperationsByBusinessKeyUtil() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        TypeDefinition roleTd = customType(5, true);
        roleTd.setTypeCode("ROLE");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", java.util.Set.of("ROLE")))
            .thenReturn(List.of(roleTd));
        // 跨类型单查返回超集（含未请求的类型/码组合），由 (resourceType, code) 二元组内存过滤
        OperationPermission typed = operation(11L, 5, "VIEW");
        OperationPermission other = operation(33L, 6, "VIEW");
        when(operationPermissionMapper.selectByTenantResourceTypesAndOpCodes(
            1L, java.util.Set.of(5), java.util.Set.of("VIEW", "MISSING")))
            .thenReturn(List.of(typed, other));

        service.deleteOperations(1L, List.of(ROLE_VIEW, new OperationKeyReq("ROLE", "MISSING")), 100L);

        // 写路径锁内直查 type_definition，不读 TYPE_VALUE/TYPE_CODE 缓存
        verifyNoInteractions(typeResolutionService);
        // 删除集合恰为请求键命中的一行；超集行（USER:VIEW 未在请求键内）不得混入
        verify(operationPermissionMapper).softDeleteBatch(eq(1L), argThat(
            ids -> ids != null && ids.size() == 1 && ids.contains(11L) && !ids.contains(33L)), any());
    }

    @Test
    @DisplayName("remove 多类型稀疏组合：仅删请求的 (type, code) 对，笛卡尔超集行（ROLE:DELETE/USER:VIEW）不误删（复评 P1 回归锁）")
    void shouldNotDeleteCartesianSupersetRowsForSparseMultiTypeKeys() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        TypeDefinition roleTd = customType(5, true);
        roleTd.setTypeCode("ROLE");
        TypeDefinition userTd = customType(6, true);
        userTd.setTypeCode("USER");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", java.util.Set.of("ROLE", "USER")))
            .thenReturn(List.of(roleTd, userTd));
        // 跨类型 SQL 笛卡尔命中四行（ROLE:VIEW 请求、ROLE:DELETE 未请求、USER:VIEW 未请求、USER:DELETE 请求）
        when(operationPermissionMapper.selectByTenantResourceTypesAndOpCodes(
            1L, java.util.Set.of(5, 6), java.util.Set.of("VIEW", "DELETE")))
            .thenReturn(List.of(operation(11L, 5, "VIEW"), operation(12L, 5, "DELETE"),
                operation(21L, 6, "VIEW"), operation(22L, 6, "DELETE")));

        // 仅请求 ROLE:VIEW 与 USER:DELETE
        service.deleteOperations(1L, List.of(ROLE_VIEW, new OperationKeyReq("USER", "DELETE")), 100L);

        // 误删即旧实现行为：笛卡尔二元组会把 ROLE:DELETE(12)/USER:VIEW(21) 一并软删
        verify(operationPermissionMapper).softDeleteBatch(eq(1L), argThat(
            ids -> ids != null && ids.size() == 2
                && ids.containsAll(List.of(11L, 22L))
                && !ids.contains(12L) && !ids.contains(21L)), any());
    }

    @Test
    @DisplayName("remove 键非空但零命中（类型解析空）早退不删除")
    void shouldSkipDeletionWhenDeleteResolvesNoEntities() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(eq(1L), eq("resource_type"), eq(java.util.Set.of("ROLE"))))
            .thenReturn(List.of());

        service.deleteOperations(1L, List.of(ROLE_VIEW), 100L);

        verifyNoInteractions(typeResolutionService);
        verify(operationPermissionMapper, never()).softDeleteBatch(any(), any(), any());
    }

    @Test
    @DisplayName("删除自定义类型操作 → 同事务级联清理该操作的首授行并重编译依赖 + 重算 AUTO_DEP；系统预置类型只重编译不清理")
    void shouldCascadeSeedRemovalAndRecomputeOnOperationDelete() {
        stubDeletableOrderExportAndServiceAudit();
        when(grantOriginDomainService.removeOperationAuthorityRootGrants(1L, java.util.Map.of(12, java.util.Set.of(31L))))
            .thenReturn(java.util.Set.of(55L));
        when(compilation.typesChanged(eq(1L), eq(Set.of("ORDER", "SERVICE")), eq(false), any())).thenReturn(Set.of(900L));
        when(autoGrantMaterializationDomainService.recomputeByResourceEntities(1L, Set.of(900L))).thenReturn(Set.of(66L));

        service.deleteOperations(1L, java.util.List.of(
            new OperationKeyReq("ORDER", "EXPORT"), new OperationKeyReq("SERVICE", "AUDIT")), 100L);

        // 仅自定义类型操作进种子清理面（系统类型 SERVICE 不入）
        verify(grantOriginDomainService).removeOperationAuthorityRootGrants(1L,
            java.util.Map.of(12, java.util.Set.of(31L)));
        verify(operationPermissionMapper).softDeleteBatch(eq(1L), any(), any());
        // 种子回收持有的角色与 AUTO_DEP 重算的角色同批登记失效
        assertEquals(Set.of(55L, 66L), PermissionChangeContext.snapshot().roleIds());
    }

    @Test
    @DisplayName("remove：授权行引用任一操作 → 20069 整批拒绝（同批未被引用的操作也不删），零副作用")
    void shouldRejectDeletionWhenOperationReferencedByGrants() {
        stubDeletableRoleViewAndDelete();
        when(roleResourcePermissionDomainService.selectReferencedOperationIds(1L, Set.of(11L, 12L)))
            .thenReturn(Set.of(11L));

        BizException error = assertThrows(BizException.class,
            () -> service.deleteOperations(1L, List.of(ROLE_VIEW, ROLE_DELETE), 100L));

        assertEquals(AccessErrorCode.OPERATION_REFERENCED.getCode(), error.getErrorCode());
        assertTrue(error.getMessage().contains("operationIds=[11]"), error.getMessage());
        assertDeleteRejectedWithoutSideEffects();
        // 授权行守卫先于其余引用面：首个引用面命中即止
        verifyNoInteractions(apiMappings, implications, conflictRules, compilation);
    }

    @Test
    @DisplayName("remove：接口映射引用操作 → 20069 整批拒绝，零副作用")
    void shouldRejectDeletionWhenOperationReferencedByApiMappings() {
        stubDeletableRoleViewAndDelete();
        doThrow(new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(), "api mappings require operations"))
            .when(apiMappings).assertOperationsUnreferenced(1L, Set.of(11L, 12L));

        BizException error = assertThrows(BizException.class,
            () -> service.deleteOperations(1L, List.of(ROLE_VIEW, ROLE_DELETE), 100L));

        assertEquals(AccessErrorCode.OPERATION_REFERENCED.getCode(), error.getErrorCode());
        assertDeleteRejectedWithoutSideEffects();
    }

    @Test
    @DisplayName("remove：蕴含边以操作为任一端 → 20069（消息带边 ID），零副作用")
    void shouldRejectDeletionWhenOperationReferencedByImplications() {
        stubDeletableRoleViewAndDelete();
        when(implications.selectByOperationIds(1L, Set.of(11L, 12L)))
            .thenReturn(List.of(edge(77L, 5, 12L, 11L)));

        BizException error = assertThrows(BizException.class,
            () -> service.deleteOperations(1L, List.of(ROLE_VIEW, ROLE_DELETE), 100L));

        assertEquals(AccessErrorCode.OPERATION_REFERENCED.getCode(), error.getErrorCode());
        assertTrue(error.getMessage().contains("operation implications=[77]"), error.getMessage());
        // 守卫只读不删：引用边不得随操作删除被级联清理
        verify(implications, never()).removeImplication(any(), any(), any(), any());
        assertDeleteRejectedWithoutSideEffects();
    }

    @Test
    @DisplayName("remove：PERM_MUTEX 规则引用操作 → 20069 整批拒绝，零副作用")
    void shouldRejectDeletionWhenOperationReferencedByConflictRules() {
        stubDeletableRoleViewAndDelete();
        doThrow(new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(), "conflict rules reference operations"))
            .when(conflictRules).assertOperationsUnreferenced(1L, Set.of(11L, 12L));

        BizException error = assertThrows(BizException.class,
            () -> service.deleteOperations(1L, List.of(ROLE_VIEW, ROLE_DELETE), 100L));

        assertEquals(AccessErrorCode.OPERATION_REFERENCED.getCode(), error.getErrorCode());
        assertDeleteRejectedWithoutSideEffects();
    }

    @Test
    @DisplayName("remove：依赖声明或编译图引用操作 → 20069 整批拒绝，不触发重编译")
    void shouldRejectDeletionWhenOperationReferencedByDependencies() {
        stubDeletableRoleViewAndDelete();
        doThrow(new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(), "dependency declarations reference operations"))
            .when(compilation).assertOperationsUnreferenced(1L, Set.of(11L, 12L));

        BizException error = assertThrows(BizException.class,
            () -> service.deleteOperations(1L, List.of(ROLE_VIEW, ROLE_DELETE), 100L));

        assertEquals(AccessErrorCode.OPERATION_REFERENCED.getCode(), error.getErrorCode());
        assertDeleteRejectedWithoutSideEffects();
        verify(compilation, never()).typesChanged(any(), any(), anyBoolean(), any());
    }

    // ========== T-ACCESS-172：蕴含边写入口（覆盖关系的唯一配置面） ==========

    @Test
    @DisplayName("addImplication：锁内解析类型与两端操作后交领域服务落库，定向重算 AUTO_DEP 不重编译声明，并登记服务编码与可见范围失效")
    void shouldAddImplicationInsideLockWithResolvedOperations() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));
        OperationPermission update = operation(12L, 15, "UPDATE");
        OperationPermission view = operation(11L, 15, "VIEW");
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "UPDATE")).thenReturn(update);
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "VIEW")).thenReturn(view);
        OperationImplication saved = edge(500L, 15, 12L, 11L);
        when(implications.addImplication(1L, update, view, 100L)).thenReturn(saved);
        when(apiMappings.selectServiceCodesByRequiredOperationTypes(1L, Set.of(15))).thenReturn(Set.of("report-service"));
        when(compilation.selectAffectedEntitiesForImplicationChange(1L, 15)).thenReturn(Set.of(900L));
        when(autoGrantMaterializationDomainService.recomputeByResourceEntities(1L, Set.of(900L))).thenReturn(Set.of(66L));

        OperationImplicationResp resp = service.addImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L);

        assertEquals(new OperationImplicationResp(500L, "REPORT", 12L, "UPDATE", 11L, "VIEW",
            saved.getCreatedAt()), resp);
        // 锁先于类型读取与两端解析
        InOrder order = inOrder(treeWriteLockSupport, typeDefinitionMapper, operationPermissionMapper, implications);
        order.verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(typeDefinitionMapper).selectByTypeKeyAndCode(1L, "resource_type", "REPORT");
        order.verify(operationPermissionMapper).selectByResourceTypeAndCode(1L, 15, "UPDATE");
        order.verify(operationPermissionMapper).selectByResourceTypeAndCode(1L, 15, "VIEW");
        order.verify(implications).addImplication(1L, update, view, 100L);
        // 覆盖关系变更不重编译声明、不重建编译边
        verify(compilation, never()).typesChanged(any(), any(), anyBoolean(), any());
        // 覆盖关系改变判定面与网关准入快照候选集：按类型广播到相关服务
        assertEquals(Set.of("report-service"), PermissionChangeContext.snapshot().serviceCodes());
        // 覆盖关系改变触发匹配输入：同事务重算受影响角色 AUTO_DEP 并登记角色失效
        verify(autoGrantMaterializationDomainService).recomputeByResourceEntities(1L, Set.of(900L));
        assertEquals(Set.of(66L), PermissionChangeContext.snapshot().roleIds());
    }

    @Test
    @DisplayName("addImplication：无映射且无受影响角色时仍显式标记可见范围失效（保证 ORG_VISIBILITY 刷新）")
    void shouldMarkVisibilityEvenWhenNoServiceCodesOrRolesAffected() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));
        OperationPermission update = operation(12L, 15, "UPDATE");
        OperationPermission view = operation(11L, 15, "VIEW");
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "UPDATE")).thenReturn(update);
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "VIEW")).thenReturn(view);
        when(implications.addImplication(1L, update, view, 100L)).thenReturn(edge(500L, 15, 12L, 11L));
        when(apiMappings.selectServiceCodesByRequiredOperationTypes(1L, Set.of(15))).thenReturn(Set.of());
        when(compilation.selectAffectedEntitiesForImplicationChange(1L, 15)).thenReturn(Set.of());
        when(autoGrantMaterializationDomainService.recomputeByResourceEntities(1L, Set.of())).thenReturn(Set.of());

        service.addImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L);

        assertFalse(PermissionChangeContext.snapshot().isEmpty());
    }

    @Test
    @DisplayName("addImplication：类型不存在 → 20021 fail-closed，不落边")
    void shouldRejectImplicationForUnknownType() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);

        BizException error = assertThrows(BizException.class,
            () -> service.addImplication(1L, new OperationImplicationReq("TYPO", "UPDATE", "VIEW"), 100L));

        assertEquals(AccessErrorCode.TYPE_CODE_NOT_FOUND.getCode(), error.getErrorCode());
        verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        verify(operationPermissionMapper, never()).selectByResourceTypeAndCode(any(), any(), any());
        verify(implications, never()).addImplication(any(), any(), any(), any());
    }

    @Test
    @DisplayName("addImplication：任一端操作不存在 → 20005，不落边")
    void shouldRejectImplicationWhenEndpointOperationMissing() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "UPDATE"))
            .thenReturn(operation(12L, 15, "UPDATE"));

        BizException error = assertThrows(BizException.class,
            () -> service.addImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L));

        assertEquals(AccessErrorCode.OPERATION_NOT_FOUND.getCode(), error.getErrorCode());
        verify(implications, never()).addImplication(any(), any(), any(), any());
    }

    @Test
    @DisplayName("addImplication：领域服务的查重/禁环拒绝原样上抛（应用层不改码），不登记失效、不触发重算")
    void shouldPropagateDomainRejectionWhenAddingImplication() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));
        OperationPermission update = operation(12L, 15, "UPDATE");
        OperationPermission view = operation(11L, 15, "VIEW");
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "UPDATE")).thenReturn(update);
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "VIEW")).thenReturn(view);
        when(implications.addImplication(1L, update, view, 100L)).thenThrow(
            new BizException(AccessErrorCode.OPERATION_IMPLICATION_CYCLE.getCode(), "cycle"));

        BizException error = assertThrows(BizException.class,
            () -> service.addImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L));

        assertEquals(AccessErrorCode.OPERATION_IMPLICATION_CYCLE.getCode(), error.getErrorCode());
        verifyNoInteractions(apiMappings, compilation, autoGrantMaterializationDomainService);
    }

    @Test
    @DisplayName("removeImplication：锁内解析后按 (类型, 覆盖方 ID, 被覆盖 ID) 交领域服务删除，并登记服务编码")
    void shouldRemoveImplicationByResolvedIds() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "UPDATE"))
            .thenReturn(operation(12L, 15, "UPDATE"));
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "VIEW"))
            .thenReturn(operation(11L, 15, "VIEW"));
        when(apiMappings.selectServiceCodesByRequiredOperationTypes(1L, Set.of(15))).thenReturn(Set.of("report-service"));
        when(implications.removeImplication(1L, 15, 12L, 11L)).thenReturn(true);
        when(compilation.selectAffectedEntitiesForImplicationChange(1L, 15)).thenReturn(Set.of(900L));
        when(autoGrantMaterializationDomainService.recomputeByResourceEntities(1L, Set.of(900L))).thenReturn(Set.of(66L));

        service.removeImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L);

        InOrder order = inOrder(treeWriteLockSupport, implications, autoGrantMaterializationDomainService);
        order.verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(implications).removeImplication(1L, 15, 12L, 11L);
        verify(compilation, never()).typesChanged(any(), any(), anyBoolean(), any());
        // 撤销覆盖关系同样触发重算：按覆盖关系推导出的事实随边移除而收缩
        order.verify(autoGrantMaterializationDomainService).recomputeByResourceEntities(1L, Set.of(900L));
        assertEquals(Set.of("report-service"), PermissionChangeContext.snapshot().serviceCodes());
        assertEquals(Set.of(66L), PermissionChangeContext.snapshot().roleIds());
    }

    @Test
    @DisplayName("removeImplication：边本就不存在（幂等重放）→ 不重编译、不重算、不登记服务编码与角色")
    void shouldSkipRecomputeWhenRemovedImplicationIsAbsent() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "UPDATE"))
            .thenReturn(operation(12L, 15, "UPDATE"));
        when(operationPermissionMapper.selectByResourceTypeAndCode(1L, 15, "VIEW"))
            .thenReturn(operation(11L, 15, "VIEW"));

        service.removeImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L);

        verify(implications).removeImplication(1L, 15, 12L, 11L);
        verifyNoInteractions(apiMappings, compilation, autoGrantMaterializationDomainService);
        assertTrue(PermissionChangeContext.snapshot().serviceCodes().isEmpty());
        assertTrue(PermissionChangeContext.snapshot().roleIds().isEmpty());
    }

    @Test
    @DisplayName("removeImplication：两端操作已不存在 → 20005，不触达删除")
    void shouldNotRemoveImplicationWhenOperationMissing() {
        when(engine.hasPermissionByCode(1L, 100L, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE))
            .thenReturn(true);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(1L, "resource_type", "REPORT")).thenReturn(customType(15, true));

        BizException error = assertThrows(BizException.class,
            () -> service.removeImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L));

        assertEquals(AccessErrorCode.OPERATION_NOT_FOUND.getCode(), error.getErrorCode());
        verify(implications, never()).removeImplication(any(), any(), any(), any());
    }

    @Test
    @DisplayName("addImplication / removeImplication：无 OPERATION:MANAGE → SecurityException，不取锁不读写")
    void shouldRejectImplicationWritesWithoutManagePermission() {
        assertThrows(SecurityException.class, () -> service.addImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L));
        assertThrows(SecurityException.class, () -> service.removeImplication(1L, REPORT_UPDATE_COVERS_VIEW, 100L));

        verifyNoInteractions(treeWriteLockSupport, typeDefinitionMapper, operationPermissionMapper, implications);
    }

    // ========== T-ACCESS-172：蕴含边读接口 ==========

    @Test
    @DisplayName("listImplications：按类型过滤组装两端业务键；两端操作缺失的孤儿边跳过")
    void shouldListImplicationsWithCodesAndSkipOrphans() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(typeResolutionService.resolveTypeValue(1L, "resource_type", "REPORT")).thenReturn(15);
            when(implications.selectByResourceTypes(1L, Set.of(15))).thenReturn(List.of(
                edge(500L, 15, 12L, 11L), edge(501L, 15, 13L, 999L), edge(502L, 99, 12L, 11L)));
            when(operationPermissionMapper.selectValidByIds(1L, Set.of(11L, 12L, 13L, 999L))).thenReturn(List.of(
                operation(11L, 15, "VIEW"), operation(12L, 15, "UPDATE"), operation(13L, 15, "DELETE")));
            when(typeResolutionService.batchResolveTypeCodes(eq(1L), eq("resource_type"), anySet()))
                .thenReturn(Map.of(15, "REPORT"));

            List<OperationImplicationResp> resp = service.listImplications(1L, "REPORT");

            assertEquals(List.of(new OperationImplicationResp(500L, "REPORT", 12L, "UPDATE", 11L, "VIEW",
                LocalDateTime.of(2026, 12, 1, 0, 0))), resp);
        }
    }

    @Test
    @DisplayName("listImplications：不带类型过滤 → 直接取全租户的边，类型码从边回填")
    void shouldListImplicationsAcrossAllTypesWhenFilterOmitted() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(implications.selectByTenantId(1L)).thenReturn(List.of(
                edge(500L, 15, 12L, 11L), edge(501L, 16, 22L, 21L)));
            when(operationPermissionMapper.selectValidByIds(1L, Set.of(11L, 12L, 21L, 22L))).thenReturn(List.of(
                operation(11L, 15, "VIEW"), operation(12L, 15, "UPDATE"),
                operation(21L, 16, "VIEW"), operation(22L, 16, "EDIT")));
            when(typeResolutionService.batchResolveTypeCodes(eq(1L), eq("resource_type"), anySet()))
                .thenReturn(Map.of(15, "REPORT", 16, "ORDER"));

            List<OperationImplicationResp> resp = service.listImplications(1L, null);

            assertEquals(List.of(
                    new OperationImplicationResp(500L, "REPORT", 12L, "UPDATE", 11L, "VIEW",
                        LocalDateTime.of(2026, 12, 1, 0, 0)),
                    new OperationImplicationResp(501L, "ORDER", 22L, "EDIT", 21L, "VIEW",
                        LocalDateTime.of(2026, 12, 1, 0, 0))), resp);
            // 不再先读全租户操作行反推类型集合
            verify(operationPermissionMapper, never()).selectByTenantAndResourceType(anyLong(), any());
        }
    }

    @Test
    @DisplayName("listImplications：无 OPERATION:VIEW → SecurityException；类型不存在 → 空列表不查边")
    void shouldGateImplicationListAndFailClosedForUnknownType() {
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            assertThrows(SecurityException.class, () -> service.listImplications(1L, "REPORT"));
            verifyNoInteractions(implications, operationPermissionMapper, typeResolutionService);

            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            when(typeResolutionService.resolveTypeValue(1L, "resource_type", "TYPO")).thenReturn(null);

            assertEquals(List.of(), service.listImplications(1L, "TYPO"));
            verifyNoInteractions(implications, operationPermissionMapper);
        }
    }

    // ========== 夹具 ==========

    private static OperationPermission operation(Long id, Integer resourceType, String code) {
        OperationPermission o = new OperationPermission();
        o.setId(id);
        o.setTenantId(1L);
        o.setResourceType(resourceType);
        o.setCode(code);
        o.setName(code);
        return o;
    }

    private static OperationImplication edge(Long id, Integer resourceType, Long parentOpId, Long impliedOpId) {
        OperationImplication edge = new OperationImplication();
        edge.setId(id);
        edge.setTenantId(1L);
        edge.setResourceType(resourceType);
        edge.setParentOpId(parentOpId);
        edge.setImpliedOpId(impliedOpId);
        edge.setCreatedAt(LocalDateTime.of(2026, 12, 1, 0, 0));
        return edge;
    }

    private static TypeDefinition customType(int typeValue, boolean isSystem) {
        TypeDefinition type = new TypeDefinition();
        type.setTenantId(1L);
        type.setTypeKey("resource_type");
        type.setTypeValue(typeValue);
        type.setIsSystem(isSystem);
        return type;
    }

    /** 模拟自增主键回填（MyBatis-Flex 单条 insert 回填 id；mock 不回填则种子行拿不到操作 ID）。 */
    private static Answer<Integer> assignId(long id) {
        return invocation -> {
            invocation.<OperationPermission>getArgument(0).setId(id);
            return 1;
        };
    }

    /** 可删除的 ROLE:VIEW(11) + ROLE:DELETE(12)：门禁、锁内直查类型定义、跨类型查询三条桩。 */
    private void stubDeletableRoleViewAndDelete() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        TypeDefinition roleTd = customType(5, true);
        roleTd.setTypeCode("ROLE");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type", Set.of("ROLE")))
            .thenReturn(List.of(roleTd));
        when(operationPermissionMapper.selectByTenantResourceTypesAndOpCodes(1L, Set.of(5), Set.of("VIEW", "DELETE")))
            .thenReturn(List.of(operation(11L, 5, "VIEW"), operation(12L, 5, "DELETE")));
    }

    /** 自定义类型 ORDER(12):EXPORT(31) + 系统类型 SERVICE(4):AUDIT(32) 两键删除的全部解析桩。 */
    private void stubDeletableOrderExportAndServiceAudit() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.OPERATION),
            isNull(), eq(OperationCode.MANAGE))).thenReturn(true);
        TypeDefinition orderTd = customType(12, false);
        orderTd.setTypeCode("ORDER");
        TypeDefinition serviceTd = customType(4, true);
        serviceTd.setTypeCode("SERVICE");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(1L, "resource_type",
                java.util.Set.of("ORDER", "SERVICE")))
            .thenReturn(List.of(orderTd, serviceTd));
        when(operationPermissionMapper.selectByTenantResourceTypesAndOpCodes(eq(1L),
                eq(java.util.Set.of(12, 4)), eq(java.util.Set.of("EXPORT", "AUDIT"))))
            .thenReturn(List.of(operation(31L, 12, "EXPORT"), operation(32L, 4, "AUDIT")));
    }

    private void assertDeleteRejectedWithoutSideEffects() {
        verify(operationPermissionMapper, never()).softDeleteBatch(any(), any(), any());
        verifyNoInteractions(grantOriginDomainService, autoGrantMaterializationDomainService);
    }
}
