package cn.ac.fage.accessmesh.access.rule.service.impl;

import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionCreateReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionDetailReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionRemoveReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionUpdateReq;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionCheckResp;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionResp;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConditionMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.impl.PermissionConditionDomainServiceImpl;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import com.mybatisflex.core.update.UpdateWrapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ConditionAppServiceImpl} 单元测试（T-ACCESS-175 条件切 CEL）。
 * <p>
 * 真实 {@link PermissionConditionDomainServiceImpl} + 真实共享 CEL 运行时（mock 领域服务会让
 * 表达式校验用例空转）。锁四组行为：①写入口表达式校验——编译/规范化后落库、可下发属性由服务端
 * 静态分析得出（请求没有该字段）、无效表达式 20031 零写入；②表达式实时校验接口；
 * ③T-PERM-029 业务键端点（detail 20006 / update 定位 / remove 按编码批量）与 T-PERM-048
 * 删除引用守卫 20059、实例级门禁、CONDITION 实例投影；④条件变更登记 markConditions。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class ConditionAppServiceImplTest {

    private static final long TENANT_ID = 1L;
    private static final long OPERATOR_ID = 100L;
    private static final long CONDITION_ID = 9L;
    private static final String CONDITION_CODE = "test";
    private static final String IP_WHITELIST = "cidrMatch(request.ip, ['10.0.0.0/8'])";

    @Mock private PermissionConditionMapper conditionMapper;
    @Mock private RoleResourcePermissionDomainService rolePermMapper;
    @Mock private QueryGate engine;
    @Mock private LocalProjectionDomainService localProjectionDomainService;
    @Mock private CacheService cacheService;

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

    private ConditionAppServiceImpl service;

    @BeforeEach
    void setUp() {
        // 新鲜行锁读取复用此单测的实体夹具；真实事务互斥由 PgIT 验证。
        org.mockito.Mockito.lenient().when(conditionMapper.selectValidByCodeForUpdate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenAnswer(call -> conditionMapper.selectValidByCode(call.getArgument(0), call.getArgument(1)));

        PermissionConditionDomainService conditionDomainService = new PermissionConditionDomainServiceImpl(
            conditionMapper, cacheService, CelConditionRuntime.create(CelRuntimeOptions.defaults()),
            ZoneOffset.UTC, (tenantId, userId) -> Optional.empty());
        service = new ConditionAppServiceImpl(conditionMapper, rolePermMapper, engine,
            localProjectionDomainService, conditionDomainService);
        // T-PERM-017 P2-A：mark 调用需绑定上下文；测试入口主动 bind，AfterEach 清理
        PermissionChangeContext.bindIfAbsent();
    }

    @AfterEach
    void tearDown() {
        PermissionChangeContext.clear();
    }

    private void givenCreatePermission() {
        when(engine.hasPermissionByCode(eq(TENANT_ID), eq(OPERATOR_ID), any(), eq((String) null), any()))
            .thenReturn(true);
    }

    private void givenUpdatePermission(String code) {
        when(engine.hasPermissionByCode(eq(TENANT_ID), eq(OPERATOR_ID), any(), eq(code), any()))
            .thenReturn(true);
    }

    private static PermissionCondition newCondition(String expression) {
        PermissionCondition c = new PermissionCondition();
        c.setId(CONDITION_ID);
        c.setTenantId(TENANT_ID);
        c.setCode(CONDITION_CODE);
        c.setName("test");
        c.setExpression(expression);
        c.setEnabled(true);
        c.setGatewayEvaluable(true);
        c.setDeleteFlag(0L);
        c.setUpdatedAt(LocalDateTime.of(2026, 8, 30, 12, 0));
        return c;
    }

    private static BizException codeOf(Throwable thrown) {
        return (BizException) thrown;
    }

    // ===== ① 写入口表达式校验 =====

    @Nested
    class CreateConditionExpression {

        @Test
        void shouldPersistNormalizedExpression_andDeriveGatewayEvaluable() {
            givenCreatePermission();

            service.createCondition(TENANT_ID, new ConditionCreateReq("c-ip", "n",
                "  request.ip != '' && cidrMatch( request.ip , ['10.0.0.0/8'] )  ", true, "d"), OPERATOR_ID);

            ArgumentCaptor<PermissionCondition> captor = ArgumentCaptor.forClass(PermissionCondition.class);
            verify(conditionMapper).insert(captor.capture());
            // 落库的是规范化文本（非请求原文）；仅引用 request.* → 可下发
            assertThat(captor.getValue().getExpression())
                .isEqualTo("request.ip != \"\" && cidrMatch(request.ip, [\"10.0.0.0/8\"])");
            assertThat(captor.getValue().getGatewayEvaluable()).isTrue();
        }

        @Test
        void shouldPersistFlatChain_whenSameOperatorGroupedOnTheRight() {
            givenCreatePermission();

            service.createCondition(TENANT_ID, new ConditionCreateReq("c-grouped", "n",
                "cidrMatch(request.ip, ['10.0.0.0/8']) && (request.dayOfWeek in [1, 2] && request.hour >= 9)",
                true, "d"), OPERATOR_ID);

            ArgumentCaptor<PermissionCondition> captor = ArgumentCaptor.forClass(PermissionCondition.class);
            verify(conditionMapper).insert(captor.capture());
            // 同运算符的冗余分组不拒绝：落库文本与去掉括号的写法相同（同一条件身份）
            assertThat(captor.getValue().getExpression()).isEqualTo(
                "cidrMatch(request.ip, [\"10.0.0.0/8\"]) && request.dayOfWeek in [1, 2] && request.hour >= 9");
        }

        @Test
        void shouldMarkNotGatewayEvaluable_whenExpressionReferencesSubjectOrResource() {
            givenCreatePermission();

            service.createCondition(TENANT_ID, new ConditionCreateReq("c-sub", "n", "subject.typeCode == 'VIP'", null, null),
                OPERATOR_ID);

            ArgumentCaptor<PermissionCondition> captor = ArgumentCaptor.forClass(PermissionCondition.class);
            verify(conditionMapper).insert(captor.capture());
            assertThat(captor.getValue().getGatewayEvaluable()).isFalse();
            // enabled 缺省 true
            assertThat(captor.getValue().getEnabled()).isTrue();
        }

        @Test
        void shouldReject20031_andWriteNothing_whenExpressionInvalid() {
            givenCreatePermission();

            for (String invalid : List.of(
                    "request.ip ==",                                 // 语法错误
                    "request.clientIp == '10.0.0.1'",                // 未声明变量
                    "request.hour + 1",                              // 非 bool 返回
                    "   ",                                           // 空白
                    "true && " + "(".repeat(2000))) {                // 无法解析的嵌套超限
                assertThatThrownBy(() -> service.createCondition(TENANT_ID,
                    new ConditionCreateReq("c-" + invalid.hashCode(), "n", invalid, null, null), OPERATOR_ID))
                    .as("expression=%s", invalid)
                    .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                        .isEqualTo(AccessErrorCode.CONDITION_RULES_INVALID.getCode()));
            }

            verify(conditionMapper, never()).insert(any(PermissionCondition.class));
            verify(localProjectionDomainService, never()).upsertConditionResource(anyLong(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean());
        }

        @Test
        void shouldReject20031_whenExpressionExceedsLengthLimit() {
            givenCreatePermission();

            // 4,096 字符上限：恰好 4,096 通过（单个长字符串字面量，AST 很小），4,097 拒绝
            String prefix = "request.ip == '";
            String atLimit = prefix + "x".repeat(4096 - prefix.length() - 1) + "'";
            String overLimit = prefix + "x".repeat(4097 - prefix.length() - 1) + "'";
            service.createCondition(TENANT_ID, new ConditionCreateReq("c-limit", "n", atLimit, null, null), OPERATOR_ID);

            assertThatThrownBy(() -> service.createCondition(TENANT_ID,
                new ConditionCreateReq("c-over", "n", overLimit, null, null), OPERATOR_ID))
                .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONDITION_RULES_INVALID.getCode()));
        }

        @Test
        void shouldDenyCreate_withoutTypeLevelPermission() {
            when(engine.hasPermissionByCode(eq(TENANT_ID), eq(OPERATOR_ID), any(), eq((String) null), any()))
                .thenReturn(false);

            assertThatThrownBy(() -> service.createCondition(TENANT_ID,
                new ConditionCreateReq("c-deny", "n", "true", null, null), OPERATOR_ID))
                .isInstanceOf(SecurityException.class);
            verify(conditionMapper, never()).insert(any(PermissionCondition.class));
        }
    }

    @Nested
    class UpdateConditionExpression {

        @Test
        void shouldRecompileAndRecomputeGatewayEvaluable_whenExpressionChanges() {
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, null, "resource.code == 'r-1'", null, null, null), OPERATOR_ID);

            ArgumentCaptor<PermissionCondition> captor = ArgumentCaptor.forClass(PermissionCondition.class);
            verify(conditionMapper).update(captor.capture());
            Map<String, Object> updates = UpdateWrapper.of(captor.getValue()).getUpdates();
            assertThat(updates).containsEntry("expression", "resource.code == \"r-1\"");
            assertThat(updates).containsEntry("gatewayEvaluable", false);
        }

        @Test
        void shouldRejectInvalidExpression_withoutTouchingRow() {
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            assertThatThrownBy(() -> service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, "改名", "request.hour ==", null, null, null), OPERATOR_ID))
                .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONDITION_RULES_INVALID.getCode()));

            verify(conditionMapper, never()).update(any(PermissionCondition.class));
        }

        @Test
        void nameOnlyUpdateMustNotRecompileStoredExpression() {
            // 只改名/停用不触碰表达式：存储表达式即使已损坏（历史脏数据）也不阻断改名与停用——
            // 停用恰恰是运维处置坏条件的手段（旧实现对最终态无差别全量校验，改名会被 20031 拒绝）
            PermissionCondition existing = newCondition("this is not a cel expression");
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(existing);
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, "仅改名", null, false, null, null), OPERATOR_ID);

            ArgumentCaptor<PermissionCondition> captor = ArgumentCaptor.forClass(PermissionCondition.class);
            verify(conditionMapper).update(captor.capture());
            assertThat(UpdateWrapper.of(captor.getValue()).getUpdates())
                .doesNotContainKeys("expression", "gatewayEvaluable");
        }

        @Test
        void descriptionClear_writesOnlyTouchedColumns() {
            // Clear 分支最小列写入锁——请求只触达 description 清空时，UpdateEntity 仅携带
            // description/updatedBy/updatedAt；回写快照其余列会在「A 清描述、B 并发改名」交错下覆盖 B 的提交
            PermissionCondition existing = newCondition(IP_WHITELIST);
            existing.setDescription("旧描述");
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(existing);
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, null, null, null, null, true), OPERATOR_ID);

            ArgumentCaptor<PermissionCondition> captor = ArgumentCaptor.forClass(PermissionCondition.class);
            verify(conditionMapper).update(captor.capture());
            Map<String, Object> updates = UpdateWrapper.of(captor.getValue()).getUpdates();
            assertThat(updates).containsOnlyKeys("id", "description", "updatedBy", "updatedAt");
            assertThat(updates.get("description")).isNull();
        }
    }

    // ===== ② 表达式实时校验接口 =====

    @Nested
    class CheckExpression {

        @Test
        void shouldReturnNormalizedTextAndGatewayEvaluable_whenValid() {
            ConditionCheckResp resp = service.checkExpression("cidrMatch( request.ip , ['10.0.0.0/8'] )");

            assertThat(resp.valid()).isTrue();
            assertThat(resp.gatewayEvaluable()).isTrue();
            assertThat(resp.normalizedExpression()).isEqualTo("cidrMatch(request.ip, [\"10.0.0.0/8\"])");
            assertThat(resp.reason()).isNull();
        }

        @Test
        void shouldAcceptSameOperatorRightGrouping_andReturnFlatText() {
            ConditionCheckResp resp = service.checkExpression(
                "request.hour >= 9 && (request.dayOfWeek in [1, 2] && request.hour < 18)");

            assertThat(resp.valid()).isTrue();
            assertThat(resp.gatewayEvaluable()).isTrue();
            assertThat(resp.normalizedExpression())
                .isEqualTo("request.hour >= 9 && request.dayOfWeek in [1, 2] && request.hour < 18");
            assertThat(resp.reason()).isNull();
        }

        @Test
        void shouldReportNotGatewayEvaluable_whenSubjectOrResourceReferenced() {
            ConditionCheckResp resp = service.checkExpression("subject.typeCode == 'VIP' || resource.code == 'r-1'");

            assertThat(resp.valid()).isTrue();
            assertThat(resp.gatewayEvaluable()).isFalse();
        }

        @Test
        void shouldReturnReasonWithoutThrowing_whenInvalid() {
            ConditionCheckResp resp = service.checkExpression("request.hour ==");

            assertThat(resp.valid()).isFalse();
            assertThat(resp.gatewayEvaluable()).isNull();
            assertThat(resp.normalizedExpression()).isNull();
            assertThat(resp.reason()).isNotBlank();
        }

        @Test
        void shouldReturnInvalid_whenBlankOrNull() {
            assertThat(service.checkExpression("  ").valid()).isFalse();
            assertThat(service.checkExpression(null).reason()).isEqualTo("表达式不能为空");
        }
    }

    // ===== ③ 业务键端点、引用守卫、门禁与投影 =====

    @Nested
    class BusinessKeyEndpoints {

        @Test
        void shouldReturnConditionWithExpressionAndUpdatedAt_whenGetByCode() {
            // T-PERM-029：detail 按业务键 code 命中，Resp 透出表达式/可下发属性/updatedAt
            PermissionCondition existing = newCondition(IP_WHITELIST);
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(existing);

            ConditionResp resp = service.getCondition(TENANT_ID, CONDITION_CODE);

            assertThat(resp.code()).isEqualTo(CONDITION_CODE);
            assertThat(resp.id()).isEqualTo(CONDITION_ID);
            assertThat(resp.expression()).isEqualTo(IP_WHITELIST);
            assertThat(resp.gatewayEvaluable()).isTrue();
            assertThat(resp.updatedAt()).isEqualTo(existing.getUpdatedAt());
        }

        @Test
        void shouldThrow20006_whenGetByUnknownCode() {
            // T-PERM-029：原 data=null 宽松语义删除，查不到抛 20006
            when(conditionMapper.selectValidByCode(TENANT_ID, "ghost")).thenReturn(null);

            assertThatThrownBy(() -> service.getCondition(TENANT_ID, "ghost"))
                .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONDITION_NOT_FOUND.getCode()));
        }

        @Test
        void shouldThrow20006_whenUpdateUnknownCode_andNoSideEffects() {
            // update 按业务键定位，未知 code 20006 且零副作用（不触达门禁/不写库）
            when(conditionMapper.selectValidByCode(TENANT_ID, "ghost")).thenReturn(null);

            assertThatThrownBy(() -> service.updateCondition(TENANT_ID,
                new ConditionUpdateReq("ghost", "rename", null, null, null, null), OPERATOR_ID))
                .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONDITION_NOT_FOUND.getCode()));
            verify(engine, never()).hasPermissionByCode(anyLong(), anyLong(), any(), any(), any());
            verify(conditionMapper, never()).update(any(PermissionCondition.class));
        }

        @Test
        void shouldListTemplatesWithExpressionAndDerivedFlag() {
            // list 只返回公共条件模板（内联条件随授权行返回，不在本列表），透出表达式与可下发属性
            PermissionCondition requestOnly = newCondition(IP_WHITELIST);
            PermissionCondition subjectBound = newCondition("subject.typeCode == 'VIP'");
            subjectBound.setGatewayEvaluable(false);
            when(conditionMapper.selectByTenantId(TENANT_ID)).thenReturn(List.of(requestOnly, subjectBound));

            assertThat(service.listConditions(TENANT_ID))
                .extracting(ConditionResp::expression, ConditionResp::gatewayEvaluable)
                .containsExactly(tuple(IP_WHITELIST, true), tuple("subject.typeCode == 'VIP'", false));
        }

        @Test
        void shouldSkipUnknownCodes_andSoftDeleteResolvedOnesOnly() {
            // remove 按编码批量，幽灵编码静默跳过（幂等语义，对齐 resource-entity/remove）
            when(conditionMapper.selectValidByCodes(eq(TENANT_ID),
                    argThat((Set<String> codes) -> codes.containsAll(List.of(CONDITION_CODE, "ghost")))))
                .thenReturn(List.of(newCondition(IP_WHITELIST)));
            when(engine.getDeniedResourceCodes(eq(TENANT_ID), eq(OPERATOR_ID), any(), anySet(), any()))
                .thenReturn(Set.of());

            service.deleteConditionsByCodes(TENANT_ID, List.of(CONDITION_CODE, "ghost"), OPERATOR_ID);

            verify(conditionMapper).softDeleteBatch(eq(TENANT_ID),
                argThat((List<Long> ids) -> ids.size() == 1 && ids.contains(CONDITION_ID)), any());
        }

        @Test
        void shouldRejectWholeBatch_whenInstanceDeleteDenied() {
            // 实例级全有或全无（T-PERM-048 定案④）：CONDITION:DELETE@code 拒绝 → 整批 SecurityException，零删除
            when(conditionMapper.selectValidByCodes(eq(TENANT_ID), anySet())).thenReturn(List.of(newCondition(IP_WHITELIST)));
            when(engine.getDeniedResourceCodes(eq(TENANT_ID), eq(OPERATOR_ID), any(), anySet(), any()))
                .thenReturn(Set.of(CONDITION_CODE));

            assertThatThrownBy(() -> service.deleteConditionsByCodes(TENANT_ID, List.of(CONDITION_CODE), OPERATOR_ID))
                .isInstanceOf(SecurityException.class);
            verify(conditionMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }

        @Test
        void shouldSkipAll_whenCodesAreBlankOnly() {
            // 全空白编码清洗后为空 → 直接返回，不触达任何查询
            service.deleteConditionsByCodes(TENANT_ID, List.of(" ", ""), OPERATOR_ID);

            verify(conditionMapper, never()).selectValidByCodes(anyLong(), anySet());
            verify(conditionMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }

        @Test
        void shouldReject20059_whenConditionReferencedByGrants() {
            // 引用守卫定案③：condition_id 挂靠引用命中 → 整批 20059（静默删除=授权静默失效）
            when(conditionMapper.selectValidByCodes(eq(TENANT_ID), anySet())).thenReturn(List.of(newCondition(IP_WHITELIST)));
            when(engine.getDeniedResourceCodes(eq(TENANT_ID), eq(OPERATOR_ID), any(), anySet(), any()))
                .thenReturn(Set.of());
            when(rolePermMapper.selectReferencedConditionIds(eq(TENANT_ID), eq(Set.of(CONDITION_ID))))
                .thenReturn(Set.of(CONDITION_ID));

            assertThatThrownBy(() -> service.deleteConditionsByCodes(TENANT_ID, List.of(CONDITION_CODE), OPERATOR_ID))
                .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONDITION_REFERENCED_BY_GRANTS.getCode()));
            verify(conditionMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }

        @Test
        void shouldReject20059_whenInstanceGrantOnProjectionRow() {
            // 引用守卫②：投影行下实例授权引用 → 20059（CONDITION:UPDATE@code 等授权行悬空防护）
            when(conditionMapper.selectValidByCodes(eq(TENANT_ID), anySet())).thenReturn(List.of(newCondition(IP_WHITELIST)));
            when(engine.getDeniedResourceCodes(eq(TENANT_ID), eq(OPERATOR_ID), any(), anySet(), any()))
                .thenReturn(Set.of());
            when(rolePermMapper.selectReferencedConditionIds(eq(TENANT_ID), anySet())).thenReturn(Set.of());
            when(localProjectionDomainService.findConditionResourceIds(eq(TENANT_ID), eq(Set.of(CONDITION_CODE))))
                .thenReturn(List.of(77L));
            when(rolePermMapper.selectValidPermIdsByResourceIds(eq(TENANT_ID), eq(List.of(77L))))
                .thenReturn(List.of(501L));

            assertThatThrownBy(() -> service.deleteConditionsByCodes(TENANT_ID, List.of(CONDITION_CODE), OPERATOR_ID))
                .satisfies(thrown -> assertThat(codeOf(thrown).getErrorCode())
                    .isEqualTo(AccessErrorCode.CONDITION_REFERENCED_BY_GRANTS.getCode()));
            verify(conditionMapper, never()).softDeleteBatch(anyLong(), anyList(), any());
        }

        @Test
        void shouldVerifyInstanceGateCode_onUpdate() {
            // 门禁升级定案④：update 门禁传 req.code()（实例级），非 null（类型级）
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, "rename", null, null, null, null), OPERATOR_ID);

            verify(engine).hasPermissionByCode(eq(TENANT_ID), eq(OPERATOR_ID),
                eq(cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode.CONDITION),
                eq(CONDITION_CODE),
                eq(cn.ac.fage.accessmesh.access.engine.constant.OperationCode.UPDATE));
        }

        @Test
        void shouldUpsertProjection_onCreate() {
            // 投影登记：create 事实行落库后同事务 upsert CONDITION 投影，status 镜像 enabled
            givenCreatePermission();

            service.createCondition(TENANT_ID, new ConditionCreateReq("c-proj", "n", "true", false, "d"), OPERATOR_ID);

            verify(localProjectionDomainService).upsertConditionResource(eq(TENANT_ID), eq("c-proj"), eq("n"), eq(false));
        }

        @Test
        void shouldMirrorProjection_onEnabledFlip() {
            // 投影镜像：update 翻转 enabled → 投影 status 跟随（停用条件自动隐出授权资源树）
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, null, null, false, null, null), OPERATOR_ID);

            verify(localProjectionDomainService).upsertConditionResource(eq(TENANT_ID), eq(CONDITION_CODE), eq("test"), eq(false));
        }

        @Test
        void shouldSoftDeleteProjection_onRemove() {
            // 投影回收：零引用删除时投影行同事务软删
            when(conditionMapper.selectValidByCodes(eq(TENANT_ID), anySet())).thenReturn(List.of(newCondition(IP_WHITELIST)));
            when(engine.getDeniedResourceCodes(eq(TENANT_ID), eq(OPERATOR_ID), any(), anySet(), any()))
                .thenReturn(Set.of());
            when(rolePermMapper.selectReferencedConditionIds(eq(TENANT_ID), anySet())).thenReturn(Set.of());

            service.deleteConditionsByCodes(TENANT_ID, List.of(CONDITION_CODE), OPERATOR_ID);

            verify(localProjectionDomainService).softDeleteConditionResources(eq(TENANT_ID), eq(Set.of(CONDITION_CODE)));
        }
    }

    @Nested
    class ConditionChangeRegistersConditionChannel {

        @Test
        void shouldMarkConditions_whenUpdateCondition() {
            // T-ACCESS-060（N19）：update 登记 markConditions（条件→服务反查由 AOP flush 统一承载）
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, "rename", null, null, null, null), OPERATOR_ID);

            assertThat(PermissionChangeContext.snapshot().conditionIds()).containsExactly(CONDITION_ID);
        }

        @Test
        void shouldMarkConditions_whenDeleteConditionsByCodes() {
            when(conditionMapper.selectValidByCodes(eq(TENANT_ID), anySet())).thenReturn(List.of(newCondition(IP_WHITELIST)));
            when(engine.getDeniedResourceCodes(eq(TENANT_ID), eq(OPERATOR_ID), any(), anySet(), any()))
                .thenReturn(Set.of());

            service.deleteConditionsByCodes(TENANT_ID, List.of(CONDITION_CODE), OPERATOR_ID);

            verify(conditionMapper).softDeleteBatch(eq(TENANT_ID), eq(List.of(CONDITION_ID)), any());
            assertThat(PermissionChangeContext.snapshot().conditionIds()).containsExactly(CONDITION_ID);
        }

        @Test
        void shouldNotTouchServiceCodesChannel_whenNoGrantsReferenceCondition() {
            // 条件未被任何 grant 引用：本入口不写 serviceCodes（反查归 AOP），条件失效本身仍登记
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, "rename", null, null, null, null), OPERATOR_ID);

            assertThat(PermissionChangeContext.snapshot().serviceCodes()).isEmpty();
            assertThat(PermissionChangeContext.snapshot().conditionIds()).containsExactly(CONDITION_ID);
        }

        @Test
        void shouldNotRegisterAnything_whenExpressionRejected() {
            when(conditionMapper.selectValidByCode(TENANT_ID, CONDITION_CODE)).thenReturn(newCondition(IP_WHITELIST));
            givenUpdatePermission(CONDITION_CODE);

            assertThatThrownBy(() -> service.updateCondition(TENANT_ID,
                new ConditionUpdateReq(CONDITION_CODE, null, "request.hour ==", null, null, null), OPERATOR_ID))
                .isInstanceOf(BizException.class);

            assertThat(PermissionChangeContext.snapshot().conditionIds()).isEmpty();
        }
    }

    @Nested
    class DtoBeanValidation {

        @Test
        void shouldEnforceLengthAndElementConstraints() {
            Validator validator = validatorFactory.getValidator();

            // 合法形态：请求 DTO 全部通过
            assertTrue(validator.validate(new ConditionCreateReq("c-1", "n", "true", null, null)).isEmpty());
            assertTrue(validator.validate(new ConditionUpdateReq("c-1", "n", "true", false, "d", null)).isEmpty());
            assertTrue(validator.validate(new ConditionRemoveReq(List.of("c-1", "c-2"))).isEmpty());
            assertTrue(validator.validate(new ConditionDetailReq("c-1")).isEmpty());

            String over64 = "c".repeat(65);
            String over128 = "n".repeat(129);
            String over512 = "d".repeat(513);

            // code 列宽/空白（create/update/detail 三 DTO + create 必填）
            assertFalse(validator.validate(new ConditionCreateReq(over64, "n", "true", null, null)).isEmpty());
            assertFalse(validator.validate(new ConditionCreateReq(" ", "n", "true", null, null)).isEmpty());
            assertFalse(validator.validate(new ConditionCreateReq("c-1", "n", " ", null, null)).isEmpty());
            assertFalse(validator.validate(new ConditionUpdateReq(over64, null, null, null, null, null)).isEmpty());
            assertFalse(validator.validate(new ConditionUpdateReq(" ", null, null, null, null, null)).isEmpty());
            assertFalse(validator.validate(new ConditionDetailReq(over64)).isEmpty());

            // name/description 列宽（超长应在 400 而非 DB 500）
            assertFalse(validator.validate(new ConditionCreateReq("c-1", over128, "true", null, null)).isEmpty());
            assertFalse(validator.validate(new ConditionCreateReq("c-1", "n", "true", null, over512)).isEmpty());
            assertFalse(validator.validate(new ConditionUpdateReq("c-1", over128, null, null, null, null)).isEmpty());
            // 只改名称的更新合法：表达式可缺省（缺省＝不重编译、不改动表达式）
            assertTrue(validator.validate(new ConditionUpdateReq("c-1", "new-name", null, null, null, null)).isEmpty());
            assertTrue(validator.validate(new ConditionUpdateReq("c-1", null, "request.hour >= 9", null, null, null)).isEmpty());

            // remove 元素级：空列表/空白元素/超长元素整批拒绝
            assertFalse(validator.validate(new ConditionRemoveReq(List.of())).isEmpty());
            assertFalse(validator.validate(new ConditionRemoveReq(List.of(" ", "c-1"))).isEmpty());
            assertFalse(validator.validate(new ConditionRemoveReq(List.of(over64))).isEmpty());
        }
    }
}
