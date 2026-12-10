package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.ConditionEnvironment;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceContext;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConditionMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService.ConditionRule;
import cn.ac.fage.accessmesh.access.rule.service.domain.impl.PermissionConditionDomainServiceImpl;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link BatchConditionEvaluator}（T-PERM-061 请求级批量条件快照，T-ACCESS-175 切 CEL）单元测试。
 * <p>
 * 真实 {@code PermissionConditionDomainServiceImpl} + 真实共享 CEL 运行时，只 mock Mapper/缓存/主体画像。
 * 锁三组行为：①公共条件四态 fail-close（DISABLED/NOT_FOUND/INVALID 拒绝——朴素批量把禁用条件当
 * 有效规则入正缓存 = 权限绕过方向）、增量装载（同 ID 至多回源一次）与「仅 OK 入正缓存」；
 * ②CEL 三维变量绑定（request.* 按部署级条件时区、subject.* 惰性读取、resource.* 取被访问资源）；
 * ③内联条件与引用损坏一律 fail-close。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class BatchConditionEvaluatorTest {

    private static final Long TENANT = 1L;
    private static final Long USER_ID = 7L;
    /** 部署级条件时区：上海比 UTC 快 8 小时，用于区分「按配置时区换算」与「按 UTC」。 */
    private static final ZoneId CONDITION_ZONE = ZoneId.of("Asia/Shanghai");
    /** UTC 2026-12-09 16:30 = 上海 2026-12-10 00:30（跨日，两个时区日期不同）。 */
    private static final LocalDateTime EVALUATED_AT = LocalDateTime.of(2026, 12, 9, 16, 30);
    private static final LocalDateTime SHANGHAI_LOCAL = EVALUATED_AT.plusHours(8);

    @Mock private PermissionConditionMapper conditionMapper;
    @Mock private CacheService cacheService;
    @Mock private CacheReadToken<ConditionRule> readToken;
    @Mock private SubjectProfileSource subjectProfiles;

    private PermissionConditionDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = serviceInZone(CONDITION_ZONE);
        // 默认缓存全 miss（各用例按需覆写为命中）
        lenient().when(cacheService.getBatch(eq(AccessCacheCatalog.CONDITION_RULES), eq(TENANT), anySet()))
            .thenReturn(Map.of());
        lenient().when(subjectProfiles.load(eq(TENANT), eq(USER_ID))).thenReturn(Optional.empty());
    }

    private PermissionConditionDomainServiceImpl serviceInZone(ZoneId zone) {
        PermissionConditionDomainServiceImpl created = new PermissionConditionDomainServiceImpl(conditionMapper,
            cacheService, CelConditionRuntime.create(CelRuntimeOptions.defaults()), zone, subjectProfiles);
        lenient().when(cacheService.beginRead(AccessCacheCatalog.CONDITION_RULES)).thenReturn(readToken);
        return created;
    }

    // ===== 夹具 =====

    private static RolePermEntry entry(Long permissionId, Long conditionId, boolean hasCondition,
                                       String inlineCondition) {
        return new RolePermEntry(permissionId, 20L, 200L, "sys:user", 1, 2L, "VIEW", "MANUAL", false,
            conditionId, hasCondition, null, false, inlineCondition, inlineCondition == null ? null : true);
    }

    private static RolePermEntry publicEntry(Long conditionId) {
        return entry(401L, conditionId, true, null);
    }

    private static RolePermEntry inlineEntry(String expression) {
        return entry(402L, null, true, expression);
    }

    private static RolePermEntry unconditionalEntry() {
        return entry(403L, null, false, null);
    }

    private static PermissionCondition dbCondition(Long id, boolean enabled, String expression) {
        PermissionCondition condition = new PermissionCondition();
        condition.setId(id);
        condition.setTenantId(TENANT);
        condition.setEnabled(enabled);
        condition.setExpression(expression);
        condition.setGatewayEvaluable(true);
        return condition;
    }

    private static ConditionEnvironment environment(String clientIp, Long userId, ResourceContext resource,
                                                    Map<String, Object> attributes) {
        return new ConditionEnvironment(clientIp, EVALUATED_AT, attributes, userId, resource);
    }

    private static ConditionEnvironment requestEnvironment(String clientIp) {
        return environment(clientIp, USER_ID, new ResourceContext("REPORT", "r-1"), Map.of());
    }

    private List<RolePermEntry> evaluate(List<RolePermEntry> entries, ConditionEnvironment environment) {
        return service.openBatchEvaluator(TENANT).evaluate(TENANT, entries, environment);
    }

    // ===== ① 公共条件四态快照 =====

    @Test
    void disabledConditionMustFailCloseInBatchSnapshot() {
        // 禁用条件（enabled=false）且表达式恒真 → 批量评估必须拒绝（朴素批量把禁用条件当有效
        // 规则入缓存=权限绕过方向）
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, false, "true")));

        List<RolePermEntry> passed = evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"));

        assertThat(passed).isEmpty();
        // 仅 OK 入正缓存：DISABLED 不回填
        verify(cacheService, never()).putBatch(any(CacheReadToken.class), eq(TENANT), any());
    }

    @Test
    void missingAndInvalidConditionsMustFailCloseInBatchSnapshot() {
        // NOT_FOUND（回源缺行）与 INVALID（存储的表达式编译失败）→ 拒绝
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L, 11L))))
            .thenReturn(List.of(dbCondition(11L, true, "request.hour ==")));

        List<RolePermEntry> passed = evaluate(List.of(publicEntry(10L), publicEntry(11L)), requestEnvironment("10.1.2.3"));

        assertThat(passed).isEmpty();
        verify(cacheService, never()).putBatch(any(CacheReadToken.class), eq(TENANT), any());
    }

    @Test
    void okConditionMustPassAndBeCachedWithRemainingTtl() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "true")));

        List<RolePermEntry> passed = evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"));

        assertThat(passed).containsExactly(publicEntry(10L));
        // 仅 OK 入正缓存（putBatch 带 beginRead 剩余 TTL），缓存值携带表达式与可下发属性
        verify(cacheService).putBatch(eq(readToken), eq(TENANT), argThat(map ->
            map != null && map.equals(Map.of(10L, new ConditionRule("true", true)))));
    }

    @Test
    void ruleStatusMustReflectSnapshotWithoutEvaluating() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L, 11L, 12L))))
            .thenReturn(List.of(dbCondition(10L, true, "false"), dbCondition(11L, false, "true"),
                dbCondition(12L, true, "request.hour ==")));
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        evaluator.preload(TENANT, Set.of(10L, 11L, 12L));

        assertThat(evaluator.ruleStatus(10L)).isEqualTo(RuleStatus.OK);
        assertThat(evaluator.ruleStatus(11L)).isEqualTo(RuleStatus.DISABLED);
        assertThat(evaluator.ruleStatus(12L)).isEqualTo(RuleStatus.INVALID);
        // 未预载的 ID 不静默当作 NOT_FOUND：状态只能在 preload 后读取（调用方漏预载是缺陷，不得被掩盖）
        assertThatThrownBy(() -> evaluator.ruleStatus(99L)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void compiledRuleMustExposeCompiledConditionOfUsableRulesWithoutExtraIo() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L, 11L, 12L))))
            .thenReturn(List.of(dbCondition(10L, true, "cidrMatch(request.ip, ['10.0.0.0/8'])"),
                dbCondition(11L, false, "true"), dbCondition(12L, true, "request.hour ==")));
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        evaluator.preload(TENANT, Set.of(10L, 11L, 12L));
        CompiledCelCondition compiled = evaluator.compiledRule(10L);

        // 规范化文本与哈希供准入快照下发；可下发属性取表达式自身的静态分析结果
        assertThat(compiled.normalizedExpression()).isEqualTo("cidrMatch(request.ip, [\"10.0.0.0/8\"])");
        assertThat(compiled.hash()).isEqualTo("aeb6cf5992810c7a1497855021774c952873fcb26f7a5102694268b96a475c14");
        assertThat(compiled.gatewayEvaluable()).isTrue();
        assertThat(evaluator.compiledRule(11L)).as("禁用条件不得下发").isNull();
        assertThat(evaluator.compiledRule(12L)).as("编译失败条件不得下发").isNull();
        // 与 ruleStatus 同一读取纪律：未预载的 ID 不静默返回 null
        assertThatThrownBy(() -> evaluator.compiledRule(99L)).isInstanceOf(IllegalStateException.class);
        verify(conditionMapper, times(1)).selectValidByIds(eq(TENANT), anySet());
    }

    @Test
    void compiledInlineMustFollowCompilationResultWithoutIo() {
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        assertThat(evaluator.compiledInline("request.hour >= 9").gatewayEvaluable()).isTrue();
        assertThat(evaluator.compiledInline("subject.userId == 1").gatewayEvaluable()).isFalse();
        assertThat(evaluator.compiledInline("request.hour ==")).as("编译失败").isNull();
        assertThat(evaluator.compiledInline(" ")).as("空白").isNull();
        assertThat(evaluator.compiledInline(null)).isNull();
        verifyNoInteractions(conditionMapper, cacheService);
    }

    @Test
    void sameConditionMustLoadAtMostOnceAcrossStages() {
        // 增量装载：同 conditionId 跨阶段（scopeAll 段 + 实例段）至多回源一次
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "true")));
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        evaluator.preload(TENANT, Set.of(10L));   // scopeAll 段
        evaluator.preload(TENANT, Set.of(10L));   // 实例段（快照已含——零 IO）
        evaluator.evaluate(TENANT, List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"));  // 评估兜底同样零回源

        verify(conditionMapper, times(1)).selectValidByIds(eq(TENANT), anySet());
    }

    @Test
    void secondStageMustNotHitCacheWhenSnapshotAlreadyCovers() {
        // 快照已覆盖时第二阶段不产生 getBatch 调用（每阶段至多一批次的零 IO 侧面）
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "true")));
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        evaluator.preload(TENANT, Set.of(10L));
        evaluator.preload(TENANT, Set.of(10L));

        verify(cacheService, times(1)).getBatch(eq(AccessCacheCatalog.CONDITION_RULES), eq(TENANT), anySet());
    }

    @Test
    void cachedHitMustShortCircuitDbLoad() {
        // 缓存命中（=OK）不回源 DB；命中表达式直接参与评估
        lenient().when(cacheService.getBatch(eq(AccessCacheCatalog.CONDITION_RULES), eq(TENANT), eq(Set.of(10L))))
            .thenReturn(Map.of(10L, new ConditionRule("cidrMatch(request.ip, ['10.0.0.0/8'])", true)));

        List<RolePermEntry> inside = evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"));
        List<RolePermEntry> outside = evaluate(List.of(publicEntry(10L)), requestEnvironment("192.168.1.1"));

        assertThat(inside).containsExactly(publicEntry(10L));
        assertThat(outside).isEmpty();
        verify(conditionMapper, never()).selectValidByIds(any(), any());
    }

    @Test
    void failedConditionMustNotReloadOrCacheWithinSameEvaluator() {
        // 失败态请求级记忆：同 ID 再次评估不二次回源（NOT_FOUND 与 DISABLED 都不回填正缓存）
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L, 11L))))
            .thenReturn(List.of(dbCondition(11L, false, "true")));
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        assertThat(evaluator.evaluate(TENANT, List.of(publicEntry(10L), publicEntry(11L)), requestEnvironment("10.1.2.3"))).isEmpty();
        assertThat(evaluator.evaluate(TENANT, List.of(publicEntry(10L), publicEntry(11L)), requestEnvironment("10.1.2.3"))).isEmpty();

        verify(conditionMapper, times(1)).selectValidByIds(eq(TENANT), anySet());
        verify(cacheService, never()).putBatch(any(CacheReadToken.class), eq(TENANT), any());
    }

    // ===== ② CEL 三维变量绑定 =====

    @Test
    void requestTimeVariablesMustFollowConfiguredConditionZone() {
        // UTC 16:30 在上海已是次日 00:30：date/time/hour/dayOfWeek 全部按部署级条件时区换算
        String expression = "request.date == '" + SHANGHAI_LOCAL.toLocalDate() + "'"
            + " && request.time == '00:30'"
            + " && request.hour == 0"
            + " && request.dayOfWeek == " + SHANGHAI_LOCAL.getDayOfWeek().getValue();
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, expression)));

        assertThat(evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"))).containsExactly(publicEntry(10L));
    }

    @Test
    void sameInstantMustNotPassWhenConditionZoneIsUtc() {
        // 同一时刻换成 UTC 部署：上海次日零点半的日期条件不成立（按 UTC 换算则成立=实现读了错误时区）
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "request.date == '" + SHANGHAI_LOCAL.toLocalDate() + "'")));
        service = serviceInZone(ZoneOffset.UTC);

        assertThat(evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"))).isEmpty();
    }

    @Test
    void cidrMatchMustUseClientIpAndFailClosedOnMalformedAddress() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "cidrMatch(request.ip, ['10.0.0.0/8', '2001:db8::/32'])")));

        assertThat(evaluate(List.of(publicEntry(10L)), requestEnvironment("10.9.8.7"))).containsExactly(publicEntry(10L));
        assertThat(evaluate(List.of(publicEntry(10L)), requestEnvironment("192.168.1.1"))).isEmpty();
        // 畸形地址与无请求上下文（变量未绑定）都不得放行——哪怕网段是 0.0.0.0/0
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(11L))))
            .thenReturn(List.of(dbCondition(11L, true, "cidrMatch(request.ip, ['0.0.0.0/0'])")));
        assertThat(evaluate(List.of(publicEntry(11L)), requestEnvironment("not-an-ip"))).isEmpty();
        assertThat(evaluate(List.of(publicEntry(11L)), requestEnvironment(null))).isEmpty();
    }

    @Test
    void subjectVariablesMustLoadProfileLazilyOncePerEvaluator() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L, 11L))))
            .thenReturn(List.of(dbCondition(10L, true, "subject.typeCode == 'VIP' && subject.userId == 7"),
                dbCondition(11L, true, "subject.attrs['level'] >= 5")));
        when(subjectProfiles.load(TENANT, USER_ID))
            .thenReturn(Optional.of(new SubjectProfileSource.Profile("VIP", "u-7", Map.of("level", 5))));
        BatchConditionEvaluator evaluator = service.openBatchEvaluator(TENANT);

        List<RolePermEntry> first = evaluator.evaluate(TENANT, List.of(publicEntry(10L), publicEntry(11L)),
            requestEnvironment("10.1.2.3"));
        List<RolePermEntry> second = evaluator.evaluate(TENANT, List.of(publicEntry(10L), publicEntry(11L)),
            requestEnvironment("192.168.1.1"));

        assertThat(first).hasSize(2);
        assertThat(second).hasSize(2);
        // 两个不同的 subject 表达式、两次评估：画像一次执行只读一次
        verify(subjectProfiles, times(1)).load(TENANT, USER_ID);
    }

    @Test
    void subjectVariablesMustFailCloseWhenProfileMissing() {
        // 用户不存在/已停用（画像为空）：subject.* 不绑定 → 表达式求值失败 → 不通过
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "subject.typeCode != 'BANNED'")));

        assertThat(evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"))).isEmpty();
    }

    @Test
    void requestOnlyExpressionMustNotLoadSubjectProfile() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "request.hour >= 0")));

        assertThat(evaluate(List.of(publicEntry(10L)), requestEnvironment("10.1.2.3"))).containsExactly(publicEntry(10L));

        verifyNoInteractions(subjectProfiles);
    }

    @Test
    void resourceVariablesMustBindAccessedResourceAndBusinessAttributes() {
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "resource.typeCode == 'REPORT' && resource.code == 'r-1'")));
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(11L))))
            .thenReturn(List.of(dbCondition(11L, true, "resource.attrs['amount'] > 1000 && resource.code == 'r-1'")));
        Map<String, Object> attributes = Map.of("amount", 1500);

        // 同一次评估内：同一表达式换被访问资源，r-2 上不成立（评估记忆按资源上下文区分，不得沿用 r-1 的结论）
        var session = service.openBatchEvaluator(TENANT);
        assertThat(session.evaluate(TENANT, List.of(publicEntry(10L)),
            environment("10.1.2.3", USER_ID, new ResourceContext("REPORT", "r-1"), attributes))).containsExactly(publicEntry(10L));
        assertThat(session.evaluate(TENANT, List.of(publicEntry(10L)),
            environment("10.1.2.3", USER_ID, new ResourceContext("REPORT", "r-2"), attributes))).isEmpty();
        // 业务属性随检查请求给出：有属性时通过，没有属性时取不到值、不通过
        assertThat(evaluate(List.of(publicEntry(11L)),
            environment("10.1.2.3", USER_ID, new ResourceContext("REPORT", "r-1"), attributes))).containsExactly(publicEntry(11L));
        assertThat(evaluate(List.of(publicEntry(11L)),
            environment("10.1.2.3", USER_ID, new ResourceContext("REPORT", "r-1"), Map.of()))).isEmpty();
    }

    @Test
    void resourceCodeMustBeUnboundWhenNoConcreteResourceIsAccessed() {
        // 类型级目标（code 为空）：只绑定 typeCode；引用 resource.code 的表达式按未绑定处理，不通过
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(10L))))
            .thenReturn(List.of(dbCondition(10L, true, "resource.typeCode == 'REPORT'")));
        when(conditionMapper.selectValidByIds(eq(TENANT), eq(Set.of(11L))))
            .thenReturn(List.of(dbCondition(11L, true, "resource.code != 'blocked'")));

        assertThat(evaluate(List.of(publicEntry(10L)),
            environment("10.1.2.3", USER_ID, new ResourceContext("REPORT", null), Map.of()))).containsExactly(publicEntry(10L));
        assertThat(evaluate(List.of(publicEntry(11L)),
            environment("10.1.2.3", USER_ID, new ResourceContext("REPORT", null), Map.of()))).isEmpty();
    }

    // ===== ③ 内联条件与引用损坏 =====

    @Test
    void inlineConditionMustEvaluateOnRowWithoutPublicConditionSnapshot() {
        List<RolePermEntry> passed = evaluate(List.of(inlineEntry("cidrMatch(request.ip, ['10.0.0.0/8'])")),
            requestEnvironment("10.1.2.3"));

        assertThat(passed).hasSize(1);
        assertThat(evaluate(List.of(inlineEntry("cidrMatch(request.ip, ['10.0.0.0/8'])")), requestEnvironment("192.168.1.1"))).isEmpty();
        verifyNoInteractions(conditionMapper, cacheService);
    }

    @Test
    void brokenConditionReferenceMustFailClose() {
        // hasCondition=true 但公共/内联两列皆空（引用损坏）、内联表达式编译失败：都不得放行
        List<RolePermEntry> broken = List.of(entry(401L, null, true, null), inlineEntry("request.ip =="));

        assertThat(evaluate(broken, requestEnvironment("10.1.2.3"))).isEmpty();
        verifyNoInteractions(conditionMapper, cacheService);
    }

    @Test
    void conditionFlagInconsistencyMustFailClose() {
        // 标志与列不同步（缓存/存储损坏）：标志说有条件而列为空 → 不放行；列有条件而标志为 false → 照常评估
        RolePermEntry flagOnly = entry(401L, null, true, null);
        RolePermEntry columnOnly = entry(402L, null, false, "request.hour == 25");

        assertThat(evaluate(List.of(flagOnly, columnOnly), requestEnvironment("10.1.2.3"))).isEmpty();
    }

    @Test
    void unconditionalEntryMustPassEvenWithoutEnvironment() {
        assertThat(evaluate(List.of(unconditionalEntry()), null)).containsExactly(unconditionalEntry());
    }

    @Test
    void conditionedEntryMustFailCloseWithoutEnvironment() {
        // 没有评估环境（变量全未绑定）：带条件条目不得因「无从求值」放行
        assertThat(evaluate(List.of(publicEntry(10L)), null)).isEmpty();
    }
}
