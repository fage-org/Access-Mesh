package cn.ac.fage.accessmesh.access.rule.service.impl;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConflictRuleDetectReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConflictRuleReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConflictRuleUpdateReq;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConflictDetectResp;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConflictRuleResp;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConflictRuleMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ConflictRuleAppServiceImpl} 单元测试（T-PERM-030 建立首个用例集）。
 * <p>
 * 覆盖：类型级四档门禁（读 VIEW 三端点 + 写 CREATE/UPDATE/DELETE，2026-08-30 口径——
 * CONFLICT_RULE 无实例投影，实例级系 ID 空间错位已废弃）、detail 20020 收紧、
 * create/update 去重与 first&lt;second 规范化、update 全量覆盖（UpdateEntity 强制写列，
 * 类型切换清对侧字段）、remove 幂等跳过 + 类型级全有或全无、detect 双向匹配。
 * T-ACCESS-175：PERM_MUTEX 选了资源类型时两端操作必须都属于该类型（保存时拦截），
 * 互斥规则写入口登记 ROLE_MUTEX_RULE 失效（markConflictRules）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class ConflictRuleAppServiceImplTest {

    private static final long TENANT_ID = 1L;
    private static final long OPERATOR_ID = 100L;
    private static final long RULE_ID = 9L;

    @Mock private PermissionConflictRuleMapper conflictRuleMapper;
    @Mock private QueryGate engine;
    @Mock private PermissionConflictDomainService permissionConflictDomainService;
    @Mock private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;
    @Mock private cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService typeResolutionService;
    @Mock private OperationPermissionDomainService operationPermissionDomainService;

    private static ValidatorFactory validatorFactory;

    @BeforeAll
    static void initValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
    }

    @AfterAll
    static void closeValidator() {
        if (validatorFactory != null) {
            validatorFactory.close();
        }
    }

    private ConflictRuleAppServiceImpl service;

    @BeforeEach
    void setUp() {
        // 新鲜行锁读取复用此单测的实体夹具；真实事务互斥由 PgIT 验证。
        org.mockito.Mockito.lenient().when(conflictRuleMapper.selectValidByIdForUpdate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenAnswer(call -> conflictRuleMapper.selectValidById(call.getArgument(0), call.getArgument(1)));

        service = new ConflictRuleAppServiceImpl(conflictRuleMapper, engine, permissionConflictDomainService,
            subjectDomainService, typeResolutionService, operationPermissionDomainService);
    }

    /** 操作定义夹具：成对给出（操作 ID, 所属资源类型值）。 */
    private void givenOperations(long... idAndTypePairs) {
        List<OperationPermission> operations = new ArrayList<>();
        for (int index = 0; index < idAndTypePairs.length; index += 2) {
            OperationPermission operation = new OperationPermission();
            operation.setId(idAndTypePairs[index]);
            operation.setResourceType((int) idAndTypePairs[index + 1]);
            operations.add(operation);
        }
        when(operationPermissionDomainService.selectValidByIds(eq(TENANT_ID), anySet())).thenReturn(operations);
    }

    private static void assertValidationFailed(Throwable thrown) {
        assertThat(thrown).isInstanceOf(BizException.class)
            .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                .isEqualTo(AccessErrorCode.VALIDATION_FAILED.getCode()));
    }

    private PermissionConflictRule newRoleRule(long id, long firstRole, long secondRole) {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(id);
        rule.setTenantId(TENANT_ID);
        rule.setConflictType("ROLE_MUTEX");
        rule.setFirstAbstractRoleId(firstRole);
        rule.setSecondAbstractRoleId(secondRole);
        rule.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        rule.setUpdatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        rule.setDeleteFlag(0L);
        return rule;
    }

    private PermissionConflictRule newPermRule(long id, long firstOp, long secondOp, Integer rtv) {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(id);
        rule.setTenantId(TENANT_ID);
        rule.setConflictType("PERM_MUTEX");
        rule.setFirstOperationPermissionId(firstOp);
        rule.setSecondOperationPermissionId(secondOp);
        rule.setResourceTypeValue(rtv);
        rule.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        rule.setUpdatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        rule.setDeleteFlag(0L);
        return rule;
    }

    private void stubTypeLevelPermission(String operationCode, boolean allowed) {
        when(engine.hasPermissionByCode(eq(TENANT_ID), eq(OPERATOR_ID), eq(ResourceTypeCode.CONFLICT_RULE),
            isNull(), eq(operationCode))).thenReturn(allowed);
    }

    @Nested
    class CreateConflictRule {

        @Test
        void shouldNormalizePair_whenRoleMutexCreatedInReverseOrder() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());

            ConflictRuleReq req = new ConflictRuleReq("ROLE_MUTEX", null, null, null, 102L, 101L, "d");

            ConflictRuleResp resp = service.createConflictRule(TENANT_ID, req, OPERATOR_ID);

            ArgumentCaptor<PermissionConflictRule> captor = ArgumentCaptor.forClass(PermissionConflictRule.class);
            verify(conflictRuleMapper).insert(captor.capture());
            // first<second 规范化（对齐 schema 唯一索引注释）
            assertThat(captor.getValue().getFirstAbstractRoleId()).isEqualTo(101L);
            assertThat(captor.getValue().getSecondAbstractRoleId()).isEqualTo(102L);
            assertThat(captor.getValue().getCreatedBy()).isEqualTo(OPERATOR_ID);
            assertThat(captor.getValue().getDeleteFlag()).isZero();
            assertThat(resp.conflictType()).isEqualTo("ROLE_MUTEX");
        }

        @Test
        void shouldSetResourceTypeValue_whenPermMutexCreated() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            givenOperations(501L, 3, 504L, 3);

            ConflictRuleReq req = new ConflictRuleReq("PERM_MUTEX", 501L, 504L, 3, null, null, null);

            service.createConflictRule(TENANT_ID, req, OPERATOR_ID);

            ArgumentCaptor<PermissionConflictRule> captor = ArgumentCaptor.forClass(PermissionConflictRule.class);
            verify(conflictRuleMapper).insert(captor.capture());
            assertThat(captor.getValue().getFirstOperationPermissionId()).isEqualTo(501L);
            assertThat(captor.getValue().getSecondOperationPermissionId()).isEqualTo(504L);
            assertThat(captor.getValue().getResourceTypeValue()).isEqualTo(3);
        }

        @Test
        void shouldReject_whenConflictTypeInvalid() {
            stubTypeLevelPermission(OperationCode.CREATE, true);

            ConflictRuleReq req = new ConflictRuleReq("PRIORITY", null, null, null, 101L, 102L, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.VALIDATION_FAILED.getCode()));
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldReject_whenRoleMutexMissingRoleIds() {
            stubTypeLevelPermission(OperationCode.CREATE, true);

            ConflictRuleReq req = new ConflictRuleReq("ROLE_MUTEX", null, null, null, 101L, null, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class);
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldReject_whenPermMutexSameOperationIds() {
            // 同 id 校验先于去重查询（validateFields → isDuplicate），不触达 DB
            stubTypeLevelPermission(OperationCode.CREATE, true);

            ConflictRuleReq req = new ConflictRuleReq("PERM_MUTEX", 501L, 501L, null, null, null, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class);
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldRejectDuplicate_whenEquivalentRuleExistsBidirectionally() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            // 既有 (501,504,rtv=1)，请求 (504,501,rtv=1) 双向等价 → 20032
            // （作用域校验先于去重：两端操作须属于所选资源类型）
            givenOperations(504L, 1, 501L, 1);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID))
                .thenReturn(List.of(newPermRule(8L, 501L, 504L, 1)));

            ConflictRuleReq req = new ConflictRuleReq("PERM_MUTEX", 504L, 501L, 1, null, null, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONFLICT_RULE_DUPLICATE.getCode()));
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldTranslateUniqueViolation_toDuplicateCode() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            givenOperations(501L, 3, 504L, 3);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            when(conflictRuleMapper.insert(any(PermissionConflictRule.class)))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                    "violates unique constraint \"uk_conflict_rule_perm\""));

            ConflictRuleReq req = new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONFLICT_RULE_DUPLICATE.getCode()));
        }

        @Test
        void shouldRethrow_whenIntegrityViolationIsOtherConstraint() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            givenOperations(501L, 3, 504L, 3);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            when(conflictRuleMapper.insert(any(PermissionConflictRule.class)))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                    "violates foreign key constraint \"fk_other\""));

            ConflictRuleReq req = new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }

        @Test
        void shouldReject_whenNoTypeLevelCreatePermission() {
            stubTypeLevelPermission(OperationCode.CREATE, false);

            ConflictRuleReq req = new ConflictRuleReq("ROLE_MUTEX", null, null, null, 101L, 102L, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(SecurityException.class);
            verify(conflictRuleMapper, never()).selectByTenantId(anyLong());
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }
    }

    @Nested
    class ReadEndpointsViewGate {

        @Test
        void shouldReturnDetail_withUpdatedAt_whenViewAllowed() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                    .thenReturn(newPermRule(RULE_ID, 501L, 504L, 1));

                ConflictRuleResp resp = service.getConflictRule(TENANT_ID, RULE_ID);

                assertThat(resp.id()).isEqualTo(RULE_ID);
                assertThat(resp.resourceTypeValue()).isEqualTo(1);
                // T-PERM-030：Resp 补 updatedAt（entity 列本就存在）
                assertThat(resp.updatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 1, 0, 0));
            }
        }

        @Test
        void shouldThrow20020_whenDetailRuleMissing() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                when(conflictRuleMapper.selectValidById(999L, TENANT_ID)).thenReturn(null);

                assertThatThrownBy(() -> service.getConflictRule(TENANT_ID, 999L))
                    .isInstanceOf(BizException.class)
                    .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(AccessErrorCode.CONFLICT_RULE_NOT_FOUND.getCode()));
            }
        }

        @Test
        void shouldRejectDetail_whenNoViewPermission() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, false);

                assertThatThrownBy(() -> service.getConflictRule(TENANT_ID, RULE_ID))
                    .isInstanceOf(SecurityException.class);
                verify(conflictRuleMapper, never()).selectValidById(anyLong(), anyLong());
            }
        }

        @Test
        void shouldListAll_whenViewAllowed() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                when(conflictRuleMapper.selectByTenantId(TENANT_ID))
                    .thenReturn(List.of(newRoleRule(1L, 101L, 102L), newPermRule(2L, 501L, 504L, 1)));

                List<ConflictRuleResp> list = service.listConflictRules(TENANT_ID);

                assertThat(list).hasSize(2);
                assertThat(list.get(0).firstAbstractRoleId()).isEqualTo(101L);
                assertThat(list.get(1).firstOperationPermissionId()).isEqualTo(501L);
            }
        }

        @Test
        void shouldRejectList_whenNoViewPermission() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, false);

                assertThatThrownBy(() -> service.listConflictRules(TENANT_ID))
                    .isInstanceOf(SecurityException.class);
                verify(conflictRuleMapper, never()).selectByTenantId(anyLong());
            }
        }
    }

    @Nested
    class UpdateConflictRule {

        @Test
        void shouldFullOverwriteAndClearOppositeFields_whenTypeSwitchedToRoleMutex() {
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            // 既有 PERM_MUTEX (501,504,rtv=1)，切换为 ROLE_MUTEX (102,101)
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                .thenReturn(newPermRule(RULE_ID, 501L, 504L, 1));
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());

            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(RULE_ID, "ROLE_MUTEX",
                null, null, null, 102L, 101L, "switched");

            service.updateConflictRule(TENANT_ID, req, OPERATOR_ID);

            ArgumentCaptor<PermissionConflictRule> captor = ArgumentCaptor.forClass(PermissionConflictRule.class);
            verify(conflictRuleMapper).update(captor.capture());
            PermissionConflictRule patch = captor.getValue();
            // 全量覆盖：ROLE 字段规范化写入，PERM 对侧字段与 rtv 强制 null（可清空）
            assertThat(patch.getConflictType()).isEqualTo("ROLE_MUTEX");
            assertThat(patch.getFirstAbstractRoleId()).isEqualTo(101L);
            assertThat(patch.getSecondAbstractRoleId()).isEqualTo(102L);
            assertThat(patch.getFirstOperationPermissionId()).isNull();
            assertThat(patch.getSecondOperationPermissionId()).isNull();
            assertThat(patch.getResourceTypeValue()).isNull();
            // T-PERM-030：审计补齐（原只写 updatedAt）
            assertThat(patch.getUpdatedBy()).isEqualTo(OPERATOR_ID);
            assertThat(patch.getUpdatedAt()).isNotNull();
            assertThat(patch.getDescription()).isEqualTo("switched");
            // 强制写列锁定：UpdateEntity 代理的 updates map 须含对侧字段的显式 null 列
            // （getter 无法区分显式 set(null) 与未 set——删掉 set(null) 行本断言才失败）
            @SuppressWarnings("unchecked")
            Map<String, Object> updates =
                ((com.mybatisflex.core.update.UpdateWrapper<PermissionConflictRule>) patch).getUpdates();
            assertThat(updates).containsKey("firstOperationPermissionId");
            assertThat(updates).containsKey("secondOperationPermissionId");
            assertThat(updates).containsKey("resourceTypeValue");
            assertThat(updates.get("firstOperationPermissionId")).isNull();
            assertThat(updates.get("resourceTypeValue")).isNull();
        }

        @Test
        void shouldDeriveResourceTypeValueFromOperations_whenPermMutexUpdatePassesNull() {
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                .thenReturn(newPermRule(RULE_ID, 501L, 504L, 1));
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            givenOperations(501L, 3, 504L, 3);

            // rtv 留空时由服务端按两端操作所属类型推导写入非空类型值，不再落 null
            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(RULE_ID, "PERM_MUTEX",
                501L, 504L, null, null, null, null);

            service.updateConflictRule(TENANT_ID, req, OPERATOR_ID);

            ArgumentCaptor<PermissionConflictRule> captor = ArgumentCaptor.forClass(PermissionConflictRule.class);
            verify(conflictRuleMapper).update(captor.capture());
            assertThat(captor.getValue().getResourceTypeValue()).isEqualTo(3);
            @SuppressWarnings("unchecked")
            Map<String, Object> updates =
                ((com.mybatisflex.core.update.UpdateWrapper<PermissionConflictRule>) captor.getValue()).getUpdates();
            assertThat(updates).containsEntry("resourceTypeValue", 3);
        }

        @Test
        void shouldThrow20020_whenUpdateUnknownId_andNoSideEffects() {
            // 先解析后门禁（T-PERM-028/029 模式）：未知 id 20020 优先于权限拒绝
            when(conflictRuleMapper.selectValidById(999L, TENANT_ID)).thenReturn(null);

            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(999L, "ROLE_MUTEX",
                null, null, null, 101L, 102L, null);

            assertThatThrownBy(() -> service.updateConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONFLICT_RULE_NOT_FOUND.getCode()));
            verify(engine, never()).hasPermissionByCode(anyLong(), anyLong(), any(), any(), any());
            verify(conflictRuleMapper, never()).update(any(PermissionConflictRule.class));
        }

        @Test
        void shouldThrow20020_whenReselectReturnsNullAfterUpdate() {
            // 极小并发窗口：更新成功后 re-select 为 null（窗口内被并发软删）→ 20020 收口而非 NPE
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                .thenReturn(newRoleRule(RULE_ID, 101L, 102L))
                .thenReturn(null);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());

            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(RULE_ID, "ROLE_MUTEX",
                null, null, null, 101L, 102L, null);

            assertThatThrownBy(() -> service.updateConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONFLICT_RULE_NOT_FOUND.getCode()));
        }

        @Test
        void shouldReject_whenNoTypeLevelUpdatePermission() {
            stubTypeLevelPermission(OperationCode.UPDATE, false);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                .thenReturn(newRoleRule(RULE_ID, 101L, 102L));

            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(RULE_ID, "ROLE_MUTEX",
                null, null, null, 101L, 102L, null);

            assertThatThrownBy(() -> service.updateConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(SecurityException.class);
            verify(conflictRuleMapper, never()).update(any(PermissionConflictRule.class));
        }

        @Test
        void shouldRejectDuplicate_whenEquivalentRuleExistsExcludingSelf() {
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                .thenReturn(newPermRule(RULE_ID, 501L, 504L, 1));
            // 另一条等价规则（id 不同）→ 20032
            when(conflictRuleMapper.selectByTenantId(TENANT_ID))
                .thenReturn(List.of(newPermRule(8L, 504L, 501L, 1)));
            givenOperations(501L, 1, 504L, 1);

            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(RULE_ID, "PERM_MUTEX",
                501L, 504L, 1, null, null, null);

            assertThatThrownBy(() -> service.updateConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONFLICT_RULE_DUPLICATE.getCode()));
            verify(conflictRuleMapper, never()).update(any(PermissionConflictRule.class));
        }
    }

    @Nested
    class PermMutexScopeGuard {

        @Test
        void shouldRejectScopedRule_whenOneOperationBelongsToAnotherType() {
            // 选了类型 3，但操作 504 属于类型 2：保存时拒绝（否则规则在类型 3 的授权上永不命中，
            // 或被误配到别的类型），零写入
            stubTypeLevelPermission(OperationCode.CREATE, true);
            givenOperations(501L, 3, 504L, 2);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID,
                new ConflictRuleReq("PERM_MUTEX", 501L, 504L, 3, null, null, null), OPERATOR_ID))
                .satisfies(ConflictRuleAppServiceImplTest::assertValidationFailed);
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldRejectScopedRule_whenOperationIsMissing() {
            // 操作不存在无法证明归属：拒绝（旧实现不校验归属，本用例在旧实现下必红）
            stubTypeLevelPermission(OperationCode.CREATE, true);
            givenOperations(501L, 3);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID,
                new ConflictRuleReq("PERM_MUTEX", 501L, 504L, 3, null, null, null), OPERATOR_ID))
                .satisfies(ConflictRuleAppServiceImplTest::assertValidationFailed);
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldAcceptScopedRule_whenBothOperationsBelongToScope() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            givenOperations(501L, 3, 504L, 3);

            service.createConflictRule(TENANT_ID, new ConflictRuleReq("PERM_MUTEX", 501L, 504L, 3, null, null, null),
                OPERATOR_ID);

            verify(conflictRuleMapper).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldDeriveResourceTypeValue_andPreventDuplicates_whenRequestOmitsScope() {
            // 请求省略 resourceTypeValue 时，服务端按两端操作推导类型值并用于落库与去重
            stubTypeLevelPermission(OperationCode.CREATE, true);
            givenOperations(501L, 3, 504L, 3);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());

            service.createConflictRule(TENANT_ID, new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null),
                OPERATOR_ID);

            ArgumentCaptor<PermissionConflictRule> captor = ArgumentCaptor.forClass(PermissionConflictRule.class);
            verify(conflictRuleMapper).insert(captor.capture());
            assertThat(captor.getValue().getResourceTypeValue()).isEqualTo(3);

            // 既有 (501,504,3) 时，再以 resourceTypeValue=null 提交同一操作对必须判重 20032
            when(conflictRuleMapper.selectByTenantId(TENANT_ID))
                .thenReturn(List.of(newPermRule(8L, 501L, 504L, 3)));
            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID,
                new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null), OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONFLICT_RULE_DUPLICATE.getCode()));
        }

        @Test
        void shouldRejectCrossTypeOrMissingOperations_evenWhenRequestOmitsScope() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            // 跨类型操作对即使不传 resourceTypeValue 也必须拒绝
            givenOperations(501L, 3, 504L, 2);
            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID,
                new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null), OPERATOR_ID))
                .satisfies(ConflictRuleAppServiceImplTest::assertValidationFailed);
            // 缺失操作同样拒绝
            givenOperations(501L, 3);
            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID,
                new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null), OPERATOR_ID))
                .satisfies(ConflictRuleAppServiceImplTest::assertValidationFailed);
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldRejectScopedUpdate_whenOperationIsOutsideScope_andNotTouchRow() {
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID)).thenReturn(newPermRule(RULE_ID, 501L, 504L, null));
            givenOperations(501L, 3, 504L, 1);

            assertThatThrownBy(() -> service.updateConflictRule(TENANT_ID,
                new ConflictRuleUpdateReq(RULE_ID, "PERM_MUTEX", 501L, 504L, 3, null, null, null), OPERATOR_ID))
                .satisfies(ConflictRuleAppServiceImplTest::assertValidationFailed);
            verify(conflictRuleMapper, never()).update(any(PermissionConflictRule.class));
        }

        @Test
        void shouldReadBothOperationsInOneBatch_whenCheckingScope() {
            // 一次批量读两端操作（不逐个回查）
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            givenOperations(501L, 3, 504L, 3);

            service.createConflictRule(TENANT_ID, new ConflictRuleReq("PERM_MUTEX", 501L, 504L, 3, null, null, null),
                OPERATOR_ID);

            verify(operationPermissionDomainService).selectValidByIds(TENANT_ID, Set.of(501L, 504L));
        }
    }

    @Nested
    class WritesRegisterConflictRuleChange {

        @Test
        void roleMutexWrites_mustMarkConflictRules_whilePurePermMutexMarksVisibilityOnly() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            stubTypeLevelPermission(OperationCode.DELETE, true);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            givenOperations(501L, 3, 504L, 3);

            // 1) ROLE_MUTEX 增/改/删 → 必须登记 markConflictRules（清 ROLE_MUTEX_RULE + 广播网关）
            PermissionChangeContext.bindIfAbsent();
            try {
                service.createConflictRule(TENANT_ID, new ConflictRuleReq("ROLE_MUTEX", null, null, null, 101L, 102L, null),
                    OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged())
                    .as("ROLE_MUTEX create 登记互斥规则失效").isTrue();
            } finally {
                PermissionChangeContext.clear();
            }

            PermissionChangeContext.bindIfAbsent();
            try {
                when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                    .thenReturn(newRoleRule(RULE_ID, 101L, 102L));
                service.updateConflictRule(TENANT_ID, new ConflictRuleUpdateReq(RULE_ID, "ROLE_MUTEX",
                    null, null, null, 101L, 103L, "d"), OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged())
                    .as("ROLE_MUTEX update 登记互斥规则失效").isTrue();
            } finally {
                PermissionChangeContext.clear();
            }

            PermissionChangeContext.bindIfAbsent();
            try {
                // 从 ROLE_MUTEX 切换为 PERM_MUTEX：旧规则属 ROLE_MUTEX，仍须登记 markConflictRules
                when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                    .thenReturn(newRoleRule(RULE_ID, 101L, 102L))
                    .thenReturn(newPermRule(RULE_ID, 501L, 504L, 3));
                service.updateConflictRule(TENANT_ID, new ConflictRuleUpdateReq(RULE_ID, "PERM_MUTEX",
                    501L, 504L, 3, null, null, "d"), OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged())
                    .as("ROLE_MUTEX -> PERM_MUTEX 切换须登记互斥规则失效").isTrue();
            } finally {
                PermissionChangeContext.clear();
            }

            PermissionChangeContext.bindIfAbsent();
            try {
                when(conflictRuleMapper.selectValidByIds(eq(TENANT_ID), anySet()))
                    .thenReturn(List.of(newRoleRule(RULE_ID, 101L, 102L)));
                service.deleteConflictRulesByIds(TENANT_ID, List.of(RULE_ID), OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged())
                    .as("ROLE_MUTEX remove 登记互斥规则失效").isTrue();
            } finally {
                PermissionChangeContext.clear();
            }

            // 2) 纯 PERM_MUTEX 增/改/删 → 不触发 ROLE_MUTEX_RULE 与网关 tenantWide 广播，仅登记 visibility
            PermissionChangeContext.bindIfAbsent();
            try {
                service.createConflictRule(TENANT_ID, new ConflictRuleReq("PERM_MUTEX", 501L, 504L, 3, null, null, null),
                    OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged()).isFalse();
                assertThat(PermissionChangeContext.snapshot().visibilityChanged()).isTrue();
            } finally {
                PermissionChangeContext.clear();
            }

            PermissionChangeContext.bindIfAbsent();
            try {
                when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID))
                    .thenReturn(newPermRule(RULE_ID, 501L, 504L, 3));
                service.updateConflictRule(TENANT_ID, new ConflictRuleUpdateReq(RULE_ID, "PERM_MUTEX",
                    501L, 504L, 3, null, null, "d"), OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged()).isFalse();
                assertThat(PermissionChangeContext.snapshot().visibilityChanged()).isTrue();
            } finally {
                PermissionChangeContext.clear();
            }

            PermissionChangeContext.bindIfAbsent();
            try {
                when(conflictRuleMapper.selectValidByIds(eq(TENANT_ID), anySet()))
                    .thenReturn(List.of(newPermRule(RULE_ID, 501L, 504L, 3)));
                service.deleteConflictRulesByIds(TENANT_ID, List.of(RULE_ID), OPERATOR_ID);
                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged()).isFalse();
                assertThat(PermissionChangeContext.snapshot().visibilityChanged()).isTrue();
            } finally {
                PermissionChangeContext.clear();
            }
        }

        @Test
        void rejectedWrite_mustNotMarkConflictRules() {
            // 门禁拒绝/校验失败零写入，也不得登记失效（空登记会让切面按「有互斥规则变更」多发广播）
            PermissionChangeContext.bindIfAbsent();
            try {
                stubTypeLevelPermission(OperationCode.CREATE, false);

                assertThatThrownBy(() -> service.createConflictRule(TENANT_ID,
                    new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null), OPERATOR_ID))
                    .isInstanceOf(SecurityException.class);

                assertThat(PermissionChangeContext.snapshot().conflictRulesChanged()).isFalse();
            } finally {
                PermissionChangeContext.clear();
            }
        }
    }

    @Nested
    class RemoveConflictRules {

        @Test
        void shouldSoftDeleteResolvedIds_whenTypeLevelDeleteAllowed() {
            when(conflictRuleMapper.selectValidByIds(eq(TENANT_ID), anySet()))
                .thenReturn(List.of(newRoleRule(RULE_ID, 101L, 102L), newPermRule(8L, 501L, 504L, 1)));
            stubTypeLevelPermission(OperationCode.DELETE, true);

            service.deleteConflictRulesByIds(TENANT_ID, List.of(RULE_ID, 8L), OPERATOR_ID);

            verify(conflictRuleMapper).softDeleteBatch(eq(TENANT_ID),
                argThat((List<Long> ids) -> ids.size() == 2 && ids.containsAll(List.of(RULE_ID, 8L))), any());
        }

        @Test
        void shouldRejectWholeBatch_whenNoTypeLevelDeletePermission() {
            when(conflictRuleMapper.selectValidByIds(eq(TENANT_ID), anySet()))
                .thenReturn(List.of(newRoleRule(RULE_ID, 101L, 102L)));
            stubTypeLevelPermission(OperationCode.DELETE, false);

            assertThatThrownBy(() -> service.deleteConflictRulesByIds(TENANT_ID, List.of(RULE_ID), OPERATOR_ID))
                .isInstanceOf(SecurityException.class);
            verify(conflictRuleMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }

        @Test
        void shouldSkipGhostIds_andSoftDeleteResolvedOnesOnly() {
            // 幂等语义：不存在的 id 在解析阶段静默跳过，只软删解析出的实体
            when(conflictRuleMapper.selectValidByIds(eq(TENANT_ID), anySet()))
                .thenReturn(List.of(newRoleRule(RULE_ID, 101L, 102L)));
            stubTypeLevelPermission(OperationCode.DELETE, true);

            service.deleteConflictRulesByIds(TENANT_ID, List.of(RULE_ID, 999L), OPERATOR_ID);

            verify(conflictRuleMapper).softDeleteBatch(eq(TENANT_ID),
                argThat((List<Long> ids) -> ids.size() == 1 && ids.contains(RULE_ID)), any());
        }

        @Test
        void shouldSkipSilently_whenAllIdsGhost() {
            when(conflictRuleMapper.selectValidByIds(eq(TENANT_ID), anySet())).thenReturn(List.of());

            service.deleteConflictRulesByIds(TENANT_ID, List.of(999L), OPERATOR_ID);

            verify(engine, never()).hasPermissionByCode(anyLong(), anyLong(), any(), any(), any());
            verify(conflictRuleMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }

        @Test
        void shouldSkipSilently_whenIdsNullOrEmpty() {
            service.deleteConflictRulesByIds(TENANT_ID, null, OPERATOR_ID);
            service.deleteConflictRulesByIds(TENANT_ID, List.of(), OPERATOR_ID);

            verify(conflictRuleMapper, never()).selectValidByIds(anyLong(), anySet());
            verify(conflictRuleMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }
    }

    @Nested
    class DetectConflict {

        @Test
        void shouldReject_whenNoViewPermission() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, false);

                ConflictRuleDetectReq req = new ConflictRuleDetectReq(501L, 504L, null, null, null);

                assertThatThrownBy(() -> service.detectConflictRule(TENANT_ID, req))
                    .isInstanceOf(SecurityException.class);
                verify(conflictRuleMapper, never()).selectByTenantAndResourceType(anyLong(), any());
            }
        }

        @Test
        void shouldMatchBidirectionally_includingGlobalRulesFromMapper() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                // rtv=3 请求：Mapper SQL 语义保证 rtv 匹配或 IS NULL（全局）规则入选，
                // 服务层只做双向对象对匹配
                when(conflictRuleMapper.selectByTenantAndResourceType(TENANT_ID, 3))
                    .thenReturn(List.of(newPermRule(RULE_ID, 501L, 504L, null)));

                // 请求 (504,501) 反序 → 规则 (501,504) 双向命中
                ConflictDetectResp resp = service.detectConflictRule(TENANT_ID,
                    new ConflictRuleDetectReq(504L, 501L, 3, null, null));

                assertThat(resp.conflictDetected()).isTrue();
                assertThat(resp.matchedRules()).hasSize(1);
                assertThat(resp.matchedRules().get(0).id()).isEqualTo(RULE_ID);
            }
        }

        @Test
        void shouldReturnEmpty_whenNoPairMatches() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                when(conflictRuleMapper.selectByTenantAndResourceType(TENANT_ID, null))
                    .thenReturn(List.of(newPermRule(RULE_ID, 501L, 504L, null)));

                ConflictDetectResp resp = service.detectConflictRule(TENANT_ID,
                    new ConflictRuleDetectReq(501L, 509L, null, null, null));

                assertThat(resp.conflictDetected()).isFalse();
                assertThat(resp.matchedRules()).isEmpty();
            }
        }
    }

    @Nested
    class DtoBeanValidation {

        private final Validator validator = validatorFactory.getValidator();

        @Test
        void shouldRejectBlankConflictType_onCreate() {
            ConflictRuleReq req = new ConflictRuleReq(" ", 501L, 504L, null, null, null, null);
            assertThat(validator.validate(req)).isNotEmpty();
        }

        @Test
        void shouldRejectDescriptionOver512_onCreateAndUpdate() {
            String tooLong = "x".repeat(513);
            assertThat(validator.validate(new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, tooLong)))
                .isNotEmpty();
            assertThat(validator.validate(new ConflictRuleUpdateReq(RULE_ID, "PERM_MUTEX", 501L, 504L, null, null, null, tooLong)))
                .isNotEmpty();
        }

        @Test
        void shouldAcceptDescriptionAt512() {
            String exact = "x".repeat(512);
            assertThat(validator.validate(new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, exact)))
                .isEmpty();
        }

        @Test
        void shouldRejectNullIdOnUpdate() {
            assertThat(validator.validate(new ConflictRuleUpdateReq(null, "ROLE_MUTEX", null, null, null, 101L, 102L, null)))
                .isNotEmpty();
        }

        @Test
        void shouldAcceptRolePairFields_onDetect() {
            // T-PERM-063：detect 扩展为二选一形态，DTO 层不再有 @NotNull（对形态的约束移服务层）
            assertThat(validator.validate(new ConflictRuleDetectReq(101L, 102L, null, null, null))).isEmpty();
            assertThat(validator.validate(new ConflictRuleDetectReq(null, null, null, 201L, 202L))).isEmpty();
        }
    }

    @Nested
    class RoleMutexExistingHoldersGuard {

        @Test
        void shouldRejectCreate_whenUsersHoldBothRoles() {
            // T-PERM-063 存量守卫：旧实现无此校验、直接落库，本用例在旧实现下必红
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(permissionConflictDomainService.findUsersHoldingBothRoles(TENANT_ID, 101L, 102L))
                .thenReturn(List.of(20L, 21L, 22L));

            ConflictRuleReq req = new ConflictRuleReq("ROLE_MUTEX", null, null, null, 101L, 102L, null);

            assertThatThrownBy(() -> service.createConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(AccessErrorCode.ROLE_MUTEX_EXISTING_HOLDERS.getCode());
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldCreate_whenNoExistingHolders() {
            stubTypeLevelPermission(OperationCode.CREATE, true);
            // 请求反序 (102,101)：守卫在 first&lt;second 规范化前按原始请求序查询
            when(permissionConflictDomainService.findUsersHoldingBothRoles(TENANT_ID, 102L, 101L))
                .thenReturn(List.of());
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());

            ConflictRuleResp resp = service.createConflictRule(
                TENANT_ID, new ConflictRuleReq("ROLE_MUTEX", null, null, null, 102L, 101L, null), OPERATOR_ID);

            assertThat(resp.firstAbstractRoleId()).isEqualTo(101L);
            verify(conflictRuleMapper).insert(any(PermissionConflictRule.class));
        }

        @Test
        void shouldNotCheckHolders_onPermMutexCreate() {
            // PERM_MUTEX 分支不适用存量守卫（守卫只针对角色对）
            stubTypeLevelPermission(OperationCode.CREATE, true);
            givenOperations(501L, 3, 504L, 3);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());

            service.createConflictRule(
                TENANT_ID, new ConflictRuleReq("PERM_MUTEX", 501L, 504L, null, null, null, null), OPERATOR_ID);

            verify(permissionConflictDomainService, never()).findUsersHoldingBothRoles(anyLong(), anyLong(), anyLong());
        }

        @Test
        void shouldRejectUpdate_whenUsersHoldBothRoles() {
            PermissionConflictRule existing = newRoleRule(RULE_ID, 101L, 102L);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID)).thenReturn(existing);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of(existing));
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            when(permissionConflictDomainService.findUsersHoldingBothRoles(TENANT_ID, 301L, 302L))
                .thenReturn(List.of(20L));

            ConflictRuleUpdateReq req = new ConflictRuleUpdateReq(RULE_ID, "ROLE_MUTEX", null, null, null, 301L, 302L, null);

            assertThatThrownBy(() -> service.updateConflictRule(TENANT_ID, req, OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(AccessErrorCode.ROLE_MUTEX_EXISTING_HOLDERS.getCode());
            verify(conflictRuleMapper, never()).update(any(PermissionConflictRule.class));
        }
    }

    @Nested
    class StructuralRolePairRejection {

        private cn.ac.fage.accessmesh.access.role.entity.AbstractRole role(long id, int roleType) {
            cn.ac.fage.accessmesh.access.role.entity.AbstractRole r =
                new cn.ac.fage.accessmesh.access.role.entity.AbstractRole();
            r.setId(id);
            r.setTenantId(TENANT_ID);
            r.setRoleType(roleType);
            return r;
        }

        private void stubStructuralTypes() {
            when(typeResolutionService.batchResolveTypeValues(TENANT_ID, "role_type", Set.of("ORG", "POSITION")))
                .thenReturn(Map.of("ORG", 1, "POSITION", 2));
        }

        @Test
        void shouldRejectCreate_whenPairContainsStructuralRole() {
            // T-PERM-064：ORG/POSITION 对拒绝（投影通道闭合）；旧实现直接立规必红
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(subjectDomainService.selectValidRolesByIds(TENANT_ID, Set.of(101L, 102L)))
                .thenReturn(List.of(role(101L, 6), role(102L, 1)));
            stubStructuralTypes();

            assertThatThrownBy(() -> service.createConflictRule(
                    TENANT_ID, new ConflictRuleReq("ROLE_MUTEX", null, null, null, 101L, 102L, null), OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(AccessErrorCode.VALIDATION_FAILED.getCode());
            verify(conflictRuleMapper, never()).insert(any(PermissionConflictRule.class));
            verify(permissionConflictDomainService, never()).findUsersHoldingBothRoles(anyLong(), anyLong(), anyLong());
        }

        @Test
        void shouldRejectUpdate_whenSwitchingToStructuralPair() {
            PermissionConflictRule existing = newRoleRule(RULE_ID, 101L, 102L);
            when(conflictRuleMapper.selectValidById(RULE_ID, TENANT_ID)).thenReturn(existing);
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of(existing));
            stubTypeLevelPermission(OperationCode.UPDATE, true);
            when(subjectDomainService.selectValidRolesByIds(TENANT_ID, Set.of(301L, 302L)))
                .thenReturn(List.of(role(301L, 2), role(302L, 6)));
            stubStructuralTypes();

            assertThatThrownBy(() -> service.updateConflictRule(
                    TENANT_ID, new ConflictRuleUpdateReq(RULE_ID, "ROLE_MUTEX", null, null, null, 301L, 302L, null), OPERATOR_ID))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getErrorCode())
                .isEqualTo(AccessErrorCode.VALIDATION_FAILED.getCode());
            verify(conflictRuleMapper, never()).update(any(PermissionConflictRule.class));
        }

        @Test
        void shouldAllowFunctionalRolePair() {
            // 全功能角色对（role_type=6 BASIC）放行；角色行缺失维持惰性语义（默认空集→跳过类型检查）
            stubTypeLevelPermission(OperationCode.CREATE, true);
            when(subjectDomainService.selectValidRolesByIds(TENANT_ID, Set.of(101L, 102L)))
                .thenReturn(List.of(role(101L, 6), role(102L, 6)));
            stubStructuralTypes();
            when(permissionConflictDomainService.findUsersHoldingBothRoles(TENANT_ID, 101L, 102L))
                .thenReturn(List.of());
            when(conflictRuleMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of());
            // mock insert 需回填主键（生产由 DB 生成回写实体）
            org.mockito.Mockito.doAnswer(inv -> {
                inv.getArgument(0, PermissionConflictRule.class).setId(77L);
                return 1;
            }).when(conflictRuleMapper).insert(any(PermissionConflictRule.class));

            ConflictRuleResp resp = service.createConflictRule(
                TENANT_ID, new ConflictRuleReq("ROLE_MUTEX", null, null, null, 101L, 102L, null), OPERATOR_ID);

            assertThat(resp.id()).isEqualTo(77L);
            verify(conflictRuleMapper).insert(any(PermissionConflictRule.class));
        }
    }

    @Nested
    class DetectRoleMutexPair {

        @Test
        void shouldReturnHolders_whenRolePairDetected() {
            // T-PERM-063：角色对形态 = 立规前预检，conflictDetected 以存量持有清单判定
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                when(conflictRuleMapper.selectByConflictType(TENANT_ID,
                    cn.ac.fage.accessmesh.access.rule.enums.ConflictType.ROLE_MUTEX.getValue()))
                    .thenReturn(List.of());
                when(permissionConflictDomainService.findUsersHoldingBothRoles(TENANT_ID, 101L, 102L))
                    .thenReturn(List.of(20L, 21L));

                ConflictDetectResp resp = service.detectConflictRule(
                    TENANT_ID, new ConflictRuleDetectReq(null, null, null, 101L, 102L));

                assertThat(resp.conflictDetected()).isTrue();
                assertThat(resp.conflictedUserIds()).containsExactly(20L, 21L);
            }
        }

        @Test
        void shouldReturnNoConflict_whenNoHolders() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);
                when(conflictRuleMapper.selectByConflictType(TENANT_ID,
                    cn.ac.fage.accessmesh.access.rule.enums.ConflictType.ROLE_MUTEX.getValue()))
                    .thenReturn(List.of());
                when(permissionConflictDomainService.findUsersHoldingBothRoles(TENANT_ID, 101L, 102L))
                    .thenReturn(List.of());

                ConflictDetectResp resp = service.detectConflictRule(
                    TENANT_ID, new ConflictRuleDetectReq(null, null, null, 101L, 102L));

                assertThat(resp.conflictDetected()).isFalse();
                assertThat(resp.conflictedUserIds()).isEmpty();
            }
        }

        @Test
        void shouldReject_whenRolePairSameOnBothEnds() {
            // 评审 P2-2：A==A 恒真命中会导致「返回全部持 A 用户且 conflictDetected=true」，
            // 与预检语义矛盾（实际 create 会因「两个角色不能相同」被拒）
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);

                assertThatThrownBy(() -> service.detectConflictRule(
                        TENANT_ID, new ConflictRuleDetectReq(null, null, null, 101L, 101L)))
                    .isInstanceOf(BizException.class)
                    .extracting(ex -> ((BizException) ex).getErrorCode())
                    .isEqualTo(AccessErrorCode.VALIDATION_FAILED.getCode());
                verify(permissionConflictDomainService, never()).findUsersHoldingBothRoles(anyLong(), anyLong(), anyLong());
            }
        }

        @Test
        void shouldReject_whenBothPairsOrNeitherPresent() {
            try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
                opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR_ID);
                stubTypeLevelPermission(OperationCode.VIEW, true);

                assertThatThrownBy(() -> service.detectConflictRule(
                        TENANT_ID, new ConflictRuleDetectReq(501L, 504L, null, 101L, 102L)))
                    .isInstanceOf(BizException.class)
                    .extracting(ex -> ((BizException) ex).getErrorCode())
                    .isEqualTo(AccessErrorCode.VALIDATION_FAILED.getCode());
                assertThatThrownBy(() -> service.detectConflictRule(
                        TENANT_ID, new ConflictRuleDetectReq(null, null, null, null, null)))
                    .isInstanceOf(BizException.class);
                assertThatThrownBy(() -> service.detectConflictRule(
                        TENANT_ID, new ConflictRuleDetectReq(501L, null, null, null, 202L)))
                    .isInstanceOf(BizException.class);
            }
        }
    }
}
