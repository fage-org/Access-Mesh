package cn.ac.fage.accessmesh.access.engine.util;

import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact.AdmissionCandidateKind;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionSnapshotReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 准入快照候选投影（T-ACCESS-176，契约总册 §25.2）：每个候选以显式 {@code conditionKind} 携带条件身份，
 * 公共条件或内联条件存在时不得输出无条件；内联条件按规范化文本哈希细分；条件文本只在表达式只引用
 * {@code request.*} 时下发。
 */
class InterfaceAdmissionSnapshotProjectionTest {

    private static final TypeOperation VIEW = new TypeOperation("REPORT", "VIEW");
    private static final TypeOperation EXPORT = new TypeOperation("REPORT", "EXPORT");
    private static final String IP_WHITELIST = "cidrMatch(request.ip, ['10.0.0.0/8'])";
    private static final String IP_BLACKLIST = "!cidrMatch(request.ip, ['10.0.0.0/8'])";
    private static final String OFFICE_HOURS = "request.hour >= 9";
    private static final String VIP_ONLY = "subject.attrs.level == 'vip'";
    private static final String HR_ONLY = "subject.attrs.dept == 'hr'";

    private final CelConditionRuntime cel = CelConditionRuntime.create(CelRuntimeOptions.defaults());
    private final JsonMapper json = JsonMapper.builder().configureForJackson2().findAndAddModules().build();
    private final InterfaceAdmissionSnapshotAssembler assembler = new InterfaceAdmissionSnapshotAssembler(
        mock(OperationPermissionMapper.class), mock(TypeResolutionService.class), json, EngineLimits.unlimited(),
        ZoneOffset.UTC);

    /** 整类授权行夹具（角色 10、操作 11）；hasCondition 与条件列按给定值写入，用来构造标志与列不一致的行。 */
    private static GrantFact fact(long id, Long conditionId, boolean hasCondition, String inline) {
        return new GrantFact(id, 10L, 1, null, 11L, true, false, conditionId, hasCondition, null, "MANUAL",
            inline, null);
    }

    private List<OperationCandidateEntry> project(Map<TypeOperation, List<GrantFact>> candidates,
                                                  Map<Long, CompiledCelCondition> conditions) {
        return assembler.projectCandidates(candidates, conditions);
    }

    @Test
    void should_projectExplicitConditionIdentity_andNeverUnconditionalForConditionedRows() {
        Map<TypeOperation, List<GrantFact>> candidates = Map.of(VIEW, List.of(
            fact(1, null, false, null),        // 无条件
            fact(2, 5L, true, null),           // 公共条件，可下发
            fact(3, 6L, true, null),           // 公共条件，引用主体变量，不可下发
            fact(4, null, true, OFFICE_HOURS), // 内联，可下发
            fact(5, null, true, VIP_ONLY),     // 内联，引用主体变量，不可下发
            fact(6, null, true, HR_ONLY),      // 另一条不可下发内联：同要求同类别合并为一条回源分支
            fact(7, null, true, null)));       // 标志声称带条件但两列皆空（存储损坏形态，同样归入回源分支）
        Map<Long, CompiledCelCondition> conditions = new LinkedHashMap<>();
        conditions.put(2L, cel.compile(IP_WHITELIST));
        conditions.put(3L, cel.compile(VIP_ONLY));
        conditions.put(4L, cel.compile(OFFICE_HOURS));
        conditions.put(5L, cel.compile(VIP_ONLY));
        conditions.put(6L, cel.compile(HR_ONLY));

        List<OperationCandidateEntry> entries = project(candidates, conditions);

        assertThat(entries).extracting(OperationCandidateEntry::conditionKind)
            .containsExactly("UNCONDITIONAL", "MANAGED", "MANAGED", "INLINE", "INLINE");
        OperationCandidateEntry unconditional = entries.get(0);
        assertThat(unconditional.candidateKind()).isEqualTo("ALL");
        assertThat(unconditional.gatewayEvaluable()).isTrue();
        assertThat(unconditional.conditionExpression()).isNull();
        OperationCandidateEntry pushableManaged = entries.get(1);
        assertThat(pushableManaged.conditionId()).isEqualTo(5L);
        assertThat(pushableManaged.gatewayEvaluable()).isTrue();
        assertThat(pushableManaged.conditionExpression())
            .as("可下发的公共条件下发规范化文本")
            .isEqualTo("cidrMatch(request.ip, [\"10.0.0.0/8\"])");
        OperationCandidateEntry remoteManaged = entries.get(2);
        assertThat(remoteManaged.conditionId()).isEqualTo(6L);
        assertThat(remoteManaged.gatewayEvaluable()).isFalse();
        assertThat(remoteManaged.conditionExpression())
            .as("引用主体变量的公共条件不下发文本")
            .isNull();
        OperationCandidateEntry pushableInline = entries.get(3);
        assertThat(pushableInline.conditionId()).isNull();
        assertThat(pushableInline.gatewayEvaluable()).isTrue();
        assertThat(pushableInline.conditionExpression()).isEqualTo(OFFICE_HOURS);
        OperationCandidateEntry remoteInline = entries.get(4);
        assertThat(remoteInline.gatewayEvaluable()).isFalse();
        assertThat(remoteInline.conditionExpression())
            .as("引用主体变量的内联条件不下发文本，同要求同类别的多条不可下发内联合为一条回源占位")
            .isNull();

        // 单独验证标志声称带条件而两列皆空的损坏行：不得输出无条件
        List<OperationCandidateEntry> corruptedOnly = project(Map.of(VIEW, List.of(fact(7, null, true, null))), Map.of());
        assertThat(corruptedOnly).singleElement().satisfies(corrupted -> {
            assertThat(corrupted.conditionKind()).isEqualTo("INLINE");
            assertThat(corrupted.gatewayEvaluable()).isFalse();
            assertThat(corrupted.conditionExpression()).isNull();
        });
    }

    @Test
    void should_mergeInlineCandidatesByExpression_withinRequirementAndCandidateKind() {
        Map<TypeOperation, List<GrantFact>> candidates = Map.of(VIEW, List.of(
                fact(1, null, true, OFFICE_HOURS),
                fact(2, null, true, "request.hour>=9"), // 规范化后同一表达式：归并为一条
                fact(3, null, true, IP_BLACKLIST)),     // 不同表达式：各自成条
            EXPORT, List.of(fact(4, null, true, OFFICE_HOURS)));   // 另一要求：互不归并
        Map<Long, CompiledCelCondition> conditions = Map.of(
            1L, cel.compile(OFFICE_HOURS), 2L, cel.compile("request.hour>=9"),
            3L, cel.compile(IP_BLACKLIST), 4L, cel.compile(OFFICE_HOURS));

        List<OperationCandidateEntry> entries = project(candidates, conditions);

        assertThat(entries).hasSize(3);
        // 候选映射是 Map.of（遍历顺序随 JVM 启动变化，条目先后随它），这里只锁归并结果
        assertThat(entries).extracting(OperationCandidateEntry::operationCode, OperationCandidateEntry::conditionExpression)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("VIEW", OFFICE_HOURS),
                org.assertj.core.groups.Tuple.tuple("VIEW", "!(cidrMatch(request.ip, [\"10.0.0.0/8\"]))"),
                org.assertj.core.groups.Tuple.tuple("EXPORT", OFFICE_HOURS));
    }

    @Test
    void should_keepCandidateKindsApart_whenSameConditionIdentityAppearsAsAllAndInstance() {
        Map<TypeOperation, List<GrantFact>> candidates = Map.of(VIEW, List.of(
                new GrantFact(1L, 10L, 1, null, 11L, true, false, null, false, null, "MANUAL"),
                new GrantFact(2L, 10L, 1, 100L, 11L, false, false, null, false, null, "MANUAL"),
                fact(3, 5L, true, null),
                new GrantFact(4L, 10L, 1, 100L, 11L, false, false, 5L, true, null, "MANUAL")));
        Map<Long, CompiledCelCondition> conditions = Map.of(
            3L, cel.compile(IP_WHITELIST), 4L, cel.compile(IP_WHITELIST));

        List<OperationCandidateEntry> entries = project(candidates, conditions);

        assertThat(entries).extracting(OperationCandidateEntry::conditionKind, OperationCandidateEntry::candidateKind)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("UNCONDITIONAL", "ALL"),
                org.assertj.core.groups.Tuple.tuple("UNCONDITIONAL", "INSTANCE"),
                org.assertj.core.groups.Tuple.tuple("MANAGED", "ALL"),
                org.assertj.core.groups.Tuple.tuple("MANAGED", "INSTANCE"));
    }

    @Test
    void should_projectContextDeferredRows_asNeverLocallyEvaluable() {
        Map<TypeOperation, List<GrantFact>> candidates = Map.of(VIEW, List.of(
            new GrantFact(1L, 10L, 1, 100L, 11L, false, true, null, false, 900L, "MANUAL")));

        List<OperationCandidateEntry> entries = project(candidates, Map.of());

        assertThat(entries).singleElement().satisfies(entry -> {
            assertThat(entry.candidateKind()).isEqualTo(AdmissionCandidateKind.CONTEXT_DEFERRED.name());
            assertThat(entry.conditionKind()).isEqualTo(OperationCandidateEntry.CONDITION_CONTEXT_DEFERRED);
            assertThat(entry.gatewayEvaluable()).isFalse();
            assertThat(entry.conditionId()).isNull();
            assertThat(entry.conditionExpression()).isNull();
        });
    }

    @Test
    void should_withholdExpression_whenCompiledConditionIsMissing() {
        // 带条件行却拿不到编译结果：身份仍是带条件分支，不下发文本（网关回源在线判定），不得变成无条件
        Map<TypeOperation, List<GrantFact>> candidates = Map.of(VIEW, List.of(
            fact(1, 5L, true, null), fact(2, null, true, OFFICE_HOURS)));

        List<OperationCandidateEntry> entries = project(candidates, Map.of());

        assertThat(entries).extracting(OperationCandidateEntry::conditionKind).containsExactly("MANAGED", "INLINE");
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.gatewayEvaluable()).isFalse();
            assertThat(entry.conditionExpression()).isNull();
        });
    }

    @Test
    void should_carryConditionIdentityAndTimeZoneOnTheWire_withoutLegacyRuleOrInlineHashFields() {
        InterfaceAdmissionSnapshotAssembler shanghaiAssembler = new InterfaceAdmissionSnapshotAssembler(
            mock(OperationPermissionMapper.class), mock(TypeResolutionService.class), json, EngineLimits.unlimited(),
            ZoneId.of("Asia/Shanghai"));
        Map<TypeOperation, List<GrantFact>> candidates = Map.of(VIEW, List.of(fact(1, null, true, OFFICE_HOURS)));
        InterfaceAdmissionSnapshotReq request = new InterfaceAdmissionSnapshotReq("USER", "10", "reports");
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 2, 0);

        InterfaceAdmissionSnapshotResp snapshot = shanghaiAssembler.assemble(1L, request, 1, now, now.plusSeconds(10),
            List.of(new InterfaceAdmissionSnapshotAssembler.RouteRequirement("GET", "/api/test",
                new cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement("REPORT", "VIEW"))),
            project(candidates, Map.of(1L, cel.compile(OFFICE_HOURS))));
        JsonNode candidate = json.valueToTree(snapshot).path("operationCandidates").get(0);

        assertThat(snapshot.schemaVersion()).isEqualTo(InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION);
        assertThat(snapshot.conditionTimeZone()).isEqualTo("Asia/Shanghai");
        assertThat(json.valueToTree(snapshot).propertyNames())
            .as("快照顶层字段集（含单源下发的 conditionTimeZone）")
            .containsExactlyInAnyOrder("schemaVersion", "tenantId", "subject", "serviceCode", "generatedAt", "expiresAt",
                "configGeneration", "routes", "operationCandidates", "authorizationStage", "finalCheckRequired",
                "conditionTimeZone");
        assertThat(candidate.propertyNames()).containsExactlyInAnyOrder("resourceTypeCode", "operationCode", "conditionId",
            "gatewayEvaluable", "candidateKind", "conditionKind", "conditionExpression");
        assertThat(candidate.path("conditionKind").asString()).isEqualTo("INLINE");
        assertThat(candidate.path("conditionExpression").asString()).isEqualTo(OFFICE_HOURS);
    }
}
