package cn.ac.fage.accessmesh.access.characterization;

import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionRequest;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionTarget;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.service.PermissionCheckAppService;
import cn.ac.fage.accessmesh.access.engine.dto.BatchAuthCheckResp;
import cn.ac.fage.accessmesh.perm.common.dto.req.AuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.BatchAuthCheckReq;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import cn.ac.fage.accessmesh.access.engine.executor.RawFactsRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEvidenceCapture;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
/**
 * 互斥语义特征测试（T-PERM-081，真实 PostgreSQL + Redis）。
 * <p>
 * PQ-01／PQ-06 反例复现与留证（设计 §1.2、§10.2 D01~D03／R01~R02；断言口径=锁当前行为，
 * 2026-09-25 拍板——缺陷断言今天绿，修复任务落地当天变红强制翻转）。
 * T-PERM-089 门面链改写：getDenied*／hasPermission* 断言改经 QueryGate（判定面门面，
 * 断言与事实集保留）；批量对照极经 batchCheck 服务面（生产消费者）；
 * D02 共同集合锚直构多子句单目标（DecisionTarget——check 族多编码目标的
 * 共同集合形态——checkInterface 共同集合语义〔T-PERM-090〕的引擎契约先锚）；
 * ⑧ 互斥证据日志锁按新引擎 ConflictEvidence 形态改写（按 execution＋item＋stage＋ruleRef 聚合，
 * 独立目标分别计影响——不再合并为旧 (组,ruleId) 单行）。
 * T-ACCESS-173：判定经判定执行器表达；R01/R02 的存活集观测点从旧判定角色解析入口
 * （{@code resolveJudgementRoleIds}，已不在判定链路上）迁到范围与资源执行器的原始行读取——
 * 主体解析（有效角色＋ROLE_MUTEX 双删）是三个执行器共用的内核组件，任一入口观测等价。
 * </p>
 * <ul>
 *   <li><b>PQ-01</b>（getDenied* 跨 item 判定）：
 *       D01 锁「getDenied* 逐目标判定」并与 batchCheck 逐 item 放行对拍；
 *       D02／D03 锁正确语义锚（一个目标集合项两端同场按共同集合拒绝／同目标挂两端必须拒绝），
 *       防 T-PERM-095 修复时把互斥改没；</li>
 *   <li><b>PQ-06</b>（{@code filterRoleMutex} 顺序遍历边删边判、规则查询无 ORDER BY）：
 *       R01 两租户两规则处理序实跑锁「同规则集不同顺序不同存活集」（顺序敏感性证据；
 *       实测序由 uk_conflict_rule_role 索引扫描决定，用例以角色创建序+规则插入序双控对齐，
 *       任一执行计划下序稳定），R02 锁「只持一端不产生传递冲突」的正确语义锚。</li>
 * </ul>
 * <p>
 * 翻转状态（均已完成）：<b>T-PERM-083</b>（2026-09-26）落地 S/H-D 后 R01 翻转为终态锚
 * （对原始集一次算全部命中对、端点并集一次删净——顺序无关）；<b>T-PERM-095</b>（2026-09-26）
 * 落地逐目标判定后 D01 两断言翻转为「拒绝集为空」（独立目标各自 PERM_MUTEX——沿逐 item
 * 语义形态）。D02/D03/R02 修复前后语义不变。
 * </p>
 */
class MutexSemanticsCharacterizationPgIT extends SharedPgItBase {

    /** 反例类型段（R2BaselineFixture 注记：951~954）与覆盖关系（每类型内自洽；UPDATE 经蕴含边覆盖 VIEW） */
    private static final int TYPE_D01 = 951;
    private static final int TYPE_D02 = 952;
    private static final int TYPE_D03 = 953;
    private static final int TYPE_D04 = 954;
    /** R01/R02 存活集观测类型段（955/956）：各角色各持一条整类授权，授权行的角色集合即存活集 */
    private static final int TYPE_R01 = 955;
    private static final int TYPE_R02 = 956;
    /** S01/S02 资源类型作用域段（T-ACCESS-175）：S02 用两个类型观测作用域内外的差别 */
    private static final int TYPE_S01 = 971;
    private static final int TYPE_S02_A = 972;
    private static final int TYPE_S02_B = 973;
    private static final String CODE_R01 = "R2BMX5";
    private static final String CODE_R02 = "R2BMX6";
    private static final String CODE_D01 = "R2BMX1";
    private static final String CODE_D02 = "R2BMX2";
    private static final String CODE_D03 = "R2BMX3";
    private static final String CODE_D04 = "R2BMX4";
    private static final String CODE_S01 = "R2BMX7";
    private static final String CODE_S02_A = "R2BMX8";
    private static final String CODE_S02_B = "R2BMX9";

    @Autowired private QueryGate queryGate;
    @Autowired private DecisionExecutor decisions;
    @Autowired private ScopeAndResourceExecutor scopes;
    @Autowired private PermissionCheckAppService checkAppService;
    @Autowired private JdbcTemplate jdbc;
    /** 执行一段判定并返回其输出的 CONFLICT_DETECTED 证据行（证据不落库，T-ACCESS-164）。 */
    private static List<String> evidenceOf(Runnable judgement) {
        try (var logs = QueryEvidenceCapture.open()) {
            judgement.run();
            return logs.linesStartingWith("CONFLICT_DETECTED");
        }
    }

    private R2BaselineFixture fixture() {
        return new R2BaselineFixture(jdbc);
    }

    // ===== D01：PQ-01 getDenied* 跨 item 整批互斥过拒 vs batchCheck 逐 item 评估 =====

    @Test
    @DisplayName("D01 锚：X:VIEW 行 + Y:UPDATE 行（覆盖 VIEW）+ VIEW⊥UPDATE 规则——batchCheck 双放行，getDenied* 逐目标判定双放行（T-PERM-095 终态）")
    void shouldOverDenyAcrossItemsInGetDeniedWhileQueryBatchAllowsPerItem() {
        R2BaselineFixture fx = fixture();
        fx.newType(TYPE_D01, CODE_D01);
        long viewOp = fx.insertOperation(TYPE_D01, "VIEW");
        long updateOp = fx.insertOperation(TYPE_D01, "UPDATE", "VIEW");
        fx.insertPermMutexRule(viewOp, updateOp);
        long roleX = fx.insertRoleRow(R2BaselineFixture.TENANT, "d01-x");
        long roleY = fx.insertRoleRow(R2BaselineFixture.TENANT, "d01-y");
        long user = fx.insertUserWithRoles(R2BaselineFixture.TENANT, "d01", roleX, roleY);
        long entityX = fx.insertResourceRow(TYPE_D01, "r2b-mx-x");
        long entityY = fx.insertResourceRow(TYPE_D01, "r2b-mx-y");
        fx.insertPermRow(roleX, TYPE_D01, entityX, viewOp, false, null);
        fx.insertPermRow(roleY, TYPE_D01, entityY, updateOp, false, null);

        // 对照极：batchCheck 逐 item 评估（服务面＝生产消费者）——各 item 候选集内仅单端在场，不构成冲突
        BatchAuthCheckResp resp = checkAppService.batchCheck(R2BaselineFixture.TENANT, new BatchAuthCheckReq(
            "USER", String.valueOf(user), List.of(
                new BatchAuthCheckReq.AuthCheckItem(CODE_D01, "r2b-mx-x", "VIEW", null, null, null),
                new BatchAuthCheckReq.AuthCheckItem(CODE_D01, "r2b-mx-y", "VIEW", null, null, null)),
            null, null, null, null, Map.of()));
        assertThat(resp.items().get(0).allowed()).as("item1 子集仅 VIEW 端：单端不冲突").isTrue();
        assertThat(resp.items().get(1).allowed()).as("item2 子集仅 UPDATE 端：单端不冲突").isTrue();

        // D01 终态锚（T-PERM-095 翻转，2026-09-26）：候选按目标切分各自 PERM_MUTEX——
        // 各目标判定集合内仅单端在场，不构成冲突 → 双目标放行（设计 §10.2 D01 正确预期达成）。
        // 翻转前红跑取证 2026-09-25：旧整批 filterPermMutex 单端+单端凑成两端同场双删，
        // 实际返回两个实体 id / 两个编码
        assertThat(queryGate.getDeniedEntityIds(R2BaselineFixture.TENANT, user, CODE_D01,
                Set.of(entityX, entityY), "VIEW"))
            .as("D01：独立目标各自判定——id 轨拒绝集为空")
            .isEmpty();
        assertThat(queryGate.getDeniedResourceCodes(R2BaselineFixture.TENANT, user, CODE_D01,
                Set.of("r2b-mx-x", "r2b-mx-y"), "VIEW"))
            .as("D01：code 轨同形态——拒绝集为空")
            .isEmpty();

        // 单目标对照：判定集合内仅单端——现状与修复后语义一致，均为放行
        assertThat(queryGate.getDeniedEntityIds(R2BaselineFixture.TENANT, user, CODE_D01,
                Set.of(entityX), "VIEW"))
            .as("单目标仅 VIEW 端：任何实现下都不应被拒").isEmpty();
    }

    // ===== D02：一个目标集合项两端同场 → 共同集合拒绝（正确语义锚，修复前后不变） =====

    @Test
    @DisplayName("D02 语义锚：同样数据放进一个目标集合项（单 item 多 clause）→ 两端同场按共同集合拒绝")
    void shouldDenyAsCommonSetWhenBothEndsInOneTargetSetQuery() {
        R2BaselineFixture fx = fixture();
        fx.newType(TYPE_D02, CODE_D02);
        long viewOp = fx.insertOperation(TYPE_D02, "VIEW");
        long updateOp = fx.insertOperation(TYPE_D02, "UPDATE", "VIEW");
        fx.insertPermMutexRule(viewOp, updateOp);
        long roleX = fx.insertRoleRow(R2BaselineFixture.TENANT, "d02-x");
        long roleY = fx.insertRoleRow(R2BaselineFixture.TENANT, "d02-y");
        long user = fx.insertUserWithRoles(R2BaselineFixture.TENANT, "d02", roleX, roleY);
        long entityX = fx.insertResourceRow(TYPE_D02, "r2b-mx-x");
        long entityY = fx.insertResourceRow(TYPE_D02, "r2b-mx-y");
        fx.insertPermRow(roleX, TYPE_D02, entityX, viewOp, false, null);
        fx.insertPermRow(roleY, TYPE_D02, entityY, updateOp, false, null);

        // 核心形态：单目标的多个子句＝一个共同候选集合（设计 §2.4——check 族多编码目标的
        // 共同集合语义；checkInterface〔T-PERM-090〕的共同集合语义在执行器契约层先行锚定）。
        // 判定面继承关（check 族缺省）。
        TypeOperation view = new TypeOperation(CODE_D02, "VIEW");
        DecisionOutcome outcome = decisions.check(new DecisionRequest(R2BaselineFixture.TENANT, new User(user),
            CallerContext.of(null), List.of(new DecisionTarget("d02", List.of(
                new TargetClause(view, new ByCode("r2b-mx-x", null, null)),
                new TargetClause(view, new ByCode("r2b-mx-y", null, null))), false, null, false))))
            .outcome("d02");

        assertThat(outcome.allowed())
            .as("D02 正确语义锚：目标集合项内两端同场 → 共同集合拒绝（T-PERM-095 修复后仍须拒绝）")
            .isFalse();
        assertThat(outcome.reason()).isEqualTo(DenyReason.PERMISSION_CONFLICT);
    }


    @Test
    @DisplayName("D03 语义锚：同一实体挂 VIEW 行 + UPDATE 行（覆盖 VIEW）+ 互斥规则 → 单点/批量/getDenied 全拒")
    void shouldDenyWhenSingleTargetHoldsBothMutexEnds() {
        R2BaselineFixture fx = fixture();
        fx.newType(TYPE_D03, CODE_D03);
        long viewOp = fx.insertOperation(TYPE_D03, "VIEW");
        long updateOp = fx.insertOperation(TYPE_D03, "UPDATE", "VIEW");
        fx.insertPermMutexRule(viewOp, updateOp);
        long role = fx.insertRoleRow(R2BaselineFixture.TENANT, "d03");
        long user = fx.insertUserWithRoles(R2BaselineFixture.TENANT, "d03", role);
        long entityZ = fx.insertResourceRow(TYPE_D03, "r2b-mx-z");
        fx.insertPermRow(role, TYPE_D03, entityZ, viewOp, false, null);
        fx.insertPermRow(role, TYPE_D03, entityZ, updateOp, false, null);

        // 单点（服务面 check）：不能第一条授权提前返回——互斥两端同目标必须拒绝
        var single = checkAppService.check(R2BaselineFixture.TENANT, new AuthCheckReq(
            "USER", String.valueOf(user), CODE_D03, "r2b-mx-z", "VIEW",
            null, null, null, null, null, null, null, Map.of()));
        assertThat(single.allowed())
            .as("D03 正确语义锚：同目标两端同场必须拒绝").isFalse();
        assertThat(single.reason()).isEqualTo("PERMISSION_CONFLICT");

        // 批量 item 同形（服务面 batchCheck）
        BatchAuthCheckResp batch = checkAppService.batchCheck(R2BaselineFixture.TENANT, new BatchAuthCheckReq(
            "USER", String.valueOf(user), List.of(
                new BatchAuthCheckReq.AuthCheckItem(CODE_D03, "r2b-mx-z", "VIEW", null, null, null)),
            null, null, null, null, Map.of()));
        assertThat(batch.items().get(0).allowed()).isFalse();
        assertThat(batch.items().get(0).reason()).isEqualTo("PERMISSION_CONFLICT");

        // getDenied 单目标（集合语义对单目标=共同集合）：修复后仍应拒绝
        assertThat(queryGate.getDeniedEntityIds(R2BaselineFixture.TENANT, user, CODE_D03, Set.of(entityZ), "VIEW"))
            .as("D03：同目标两端 → getDenied 必含该目标（T-PERM-095 修复后不变）")
            .containsExactly(entityZ);
        assertThat(queryGate.hasPermissionByEntityId(R2BaselineFixture.TENANT, user, CODE_D03, entityZ, "VIEW"))
            .isFalse();
    }

    // ===== getDenied* 互斥证据日志锁（T-PERM-089 起按新引擎 ConflictEvidence 形态） =====

    @Test
    @DisplayName("getDenied 证据日志锁：两目标各自两端同场触发同规则 → 两条 item 级 CONFLICT_DETECTED 证据行（同规则、affected 各自目标）；未触发规则不出现")
    void getDeniedMutexAuditMustAggregatePerRuleAcrossTargets() {
        R2BaselineFixture fx = fixture();
        fx.newType(TYPE_D04, CODE_D04);
        long viewOp = fx.insertOperation(TYPE_D04, "VIEW");
        long updateOp = fx.insertOperation(TYPE_D04, "UPDATE", "VIEW");
        long triggeredRuleId = fx.insertPermMutexRule(viewOp, updateOp);
        // 未触发规则端点：同类型 NEVER 位（无任何条目持有 → 两端不同场，永不触发）
        long neverOp = fx.insertOperation(TYPE_D04, "NEVER");
        long untriggeredRuleId = fx.insertPermMutexRule(neverOp, viewOp);
        long role = fx.insertRoleRow(R2BaselineFixture.TENANT, "d04");
        long user = fx.insertUserWithRoles(R2BaselineFixture.TENANT, "d04", role);
        long entityA = fx.insertResourceRow(TYPE_D04, "r2b-mx-a");
        long entityB = fx.insertResourceRow(TYPE_D04, "r2b-mx-b");
        // 两目标各挂双行（各自判定集合内两端同场 → 同规则冲突，D03 语义×2）
        fx.insertPermRow(role, TYPE_D04, entityA, viewOp, false, null);
        fx.insertPermRow(role, TYPE_D04, entityA, updateOp, false, null);
        fx.insertPermRow(role, TYPE_D04, entityB, viewOp, false, null);
        fx.insertPermRow(role, TYPE_D04, entityB, updateOp, false, null);

        AtomicReference<Set<Long>> deniedRef = new AtomicReference<>();
        List<String> summaries = evidenceOf(() -> deniedRef.set(queryGate.getDeniedEntityIds(R2BaselineFixture.TENANT, user, CODE_D04,
            Set.of(entityA, entityB), "VIEW")));
        assertThat(deniedRef.get())
            .as("两目标各自两端同场：逐目标判拒（D03 语义×2，修复后不变）")
            .containsExactlyInAnyOrder(entityA, entityB);

        // 新引擎受控证据输出（T-PERM-088 聚合口径；T-ACCESS-164 起为日志）：按 execution＋item＋stage＋ruleRef 聚合——独立目标
        // key 不同应分别计影响（设计 §6.1），两目标同规则 = 两条证据行（旧 (组,ruleId) 跨目标
        // 合并单行形态随旧执行体退场；「hitItemCount=2」聚合语义由 item 级两行分别承载）。
        assertThat(summaries).as("两目标同规则 = 两条证据行").hasSize(2);
        assertThat(summaries)
            .allSatisfy(summary -> assertThat(summary)
                .contains("rule=" + triggeredRuleId)
                .contains("stage=INSTANCE")
                .contains("completion=COMPLETE"));
        // 独立目标分别计影响：两条行各自 affected 只含本目标 key
        assertThat(summaries).anySatisfy(summary -> assertThat(summary).contains("item=" + entityA));
        assertThat(summaries).anySatisfy(summary -> assertThat(summary).contains("item=" + entityB));
        // 未触发规则端点不出现
        assertThat(summaries).noneSatisfy(summary -> assertThat(summary).contains("rule=" + untriggeredRuleId));
    }

    // ===== R01：角色互斥 S/H-D 全命中确定化（原 PQ-06 顺序依赖反例锚，2026-09-26 T-PERM-083 翻转为终态锚） =====

    @Test
    @DisplayName("R01 锚：{A,B,C,D}+规则 A-B/B-C——两租户两规则序存活集均为「仅 D」且相等（S/H-D 顺序无关）")
    void shouldProduceOrderIndependentRoleSurvivalUnderChainedMutexRules() {
        R2BaselineFixture fx = fixture();
        // 规则处理序双控（selectByConflictType 无 ORDER BY，PG 实际走 uk_conflict_rule_role 索引扫描，
        // 返回序=first_abstract_role_id 索引序，非堆插入序——实测取证 2026-09-25）：
        // 角色创建序决定索引序（id 越小排越前）+ 规则插入序决定堆序，两者对齐后任一执行计划下序稳定。
        // 租户 A：创建序 A,B,C,D → A-B 索引序在前；租户 B：创建序 B,C,D,A → B-C 索引序在前。
        Map<String, Long> graphA = seedChainedMutexRoles(fx, R2BaselineFixture.TENANT_R1A, "r01a",
            "A", "B", "C", "D");
        Map<String, Long> graphB = seedChainedMutexRoles(fx, R2BaselineFixture.TENANT_R1B, "r01b",
            "B", "C", "D", "A");
        fx.newType(TYPE_R01, CODE_R01);
        long r01View = fx.insertOperation(TYPE_R01, "VIEW");
        graphA.values().forEach(role -> grantObservationRow(R2BaselineFixture.TENANT_R1A, role, TYPE_R01, r01View));
        graphB.values().forEach(role -> grantObservationRow(R2BaselineFixture.TENANT_R1B, role, TYPE_R01, r01View));
        fx.insertRoleMutexRule(R2BaselineFixture.TENANT_R1A, graphA.get("A"), graphA.get("B"));
        fx.insertRoleMutexRule(R2BaselineFixture.TENANT_R1A, graphA.get("B"), graphA.get("C"));
        fx.insertRoleMutexRule(R2BaselineFixture.TENANT_R1B, graphB.get("B"), graphB.get("C"));
        // 生产写路径 normalizePair 钉死存库 first_id < second_id（schema 表注释契约）——租户 B
        // 的 A-B 规则按生产形态直插 (B,A)：索引键 (idB,idA) 仍排在 (B,C) 之后（first 同 B、
        // second C<A），处理序与结果 {A,D} 与未规范化形态一致，数据形态生产可达
        fx.insertRoleMutexRule(R2BaselineFixture.TENANT_R1B, graphB.get("B"), graphB.get("A"));

        long holderA = fx.insertUserWithRoles(R2BaselineFixture.TENANT_R1A, "r01a-holder",
            graphA.get("A"), graphA.get("B"), graphA.get("C"), graphA.get("D"));
        long holderB = fx.insertUserWithRoles(R2BaselineFixture.TENANT_R1B, "r01b-holder",
            graphB.get("A"), graphB.get("B"), graphB.get("C"), graphB.get("D"));

        Set<String> survivalA = labelsOf(judgementRoleIdsOf(R2BaselineFixture.TENANT_R1A, holderA), graphA);
        Set<String> survivalB = labelsOf(judgementRoleIdsOf(R2BaselineFixture.TENANT_R1B, holderB), graphB);

        // S/H-D 终态锚（T-PERM-083，2026-09-26 翻转）：对原始集 {A,B,C,D} 一次算全部命中对
        // H={(A,B),(B,C)}、端点并集 D={A,B,C} 一次删净 → 两租户存活集均为「仅 D」。
        // 翻转前红跑取证 2026-09-25：租户 A（规则序 A-B→B-C）实际 ["C","D"]、
        // 租户 B（规则序 B-C→A-B）实际 {A,D}——顺序依赖证据留档。
        assertThat(survivalA)
            .as("S/H-D（租户 A，规则序 A-B→B-C）：全命中端点一次删净 → 仅 D")
            .containsExactlyInAnyOrder("D");
        assertThat(survivalB)
            .as("S/H-D（租户 B，规则序 B-C→A-B）：全命中端点一次删净 → 仅 D")
            .containsExactlyInAnyOrder("D");
        // 顺序无关性锚：同规则集、同持有集、不同规则处理序 → 存活集相等
        // （翻转前本断言为 isNotEqualTo 并绿跑通过，作为顺序敏感性反证留档）
        assertThat(survivalA)
            .as("S/H-D 顺序无关：两种规则处理序产生相同结果")
            .isEqualTo(survivalB);
    }

    // ===== R02：只持一端不产生传递冲突（正确语义锚，修复前后不变） =====

    @Test
    @DisplayName("R02 语义锚：只持 {A,C,D}（不持 B）→ 规则 A-B/B-C 均不触发，全保留无传递冲突")
    void shouldKeepAllRolesWhenOnlyOneEndOfEachRuleHeld() {
        R2BaselineFixture fx = fixture();
        Map<String, Long> graph = seedChainedMutexRoles(fx, R2BaselineFixture.TENANT_R2, "r02",
            "A", "B", "C", "D");
        fx.newType(TYPE_R02, CODE_R02);
        long r02View = fx.insertOperation(TYPE_R02, "VIEW");
        graph.values().forEach(role -> grantObservationRow(R2BaselineFixture.TENANT_R2, role, TYPE_R02, r02View));
        long partialUser = fx.insertUserWithRoles(R2BaselineFixture.TENANT_R2, "r02-partial",
            graph.get("A"), graph.get("C"), graph.get("D"));   // 不持 B：各规则最多单端在场
        fx.insertRoleMutexRule(R2BaselineFixture.TENANT_R2, graph.get("A"), graph.get("B"));
        fx.insertRoleMutexRule(R2BaselineFixture.TENANT_R2, graph.get("B"), graph.get("C"));

        Set<String> survival = labelsOf(judgementRoleIdsOf(R2BaselineFixture.TENANT_R2, partialUser), graph);

        assertThat(survival)
            .as("R02 正确语义锚：两端不同场不触发、无传递冲突（T-PERM-083 修复后不变）")
            .containsExactlyInAnyOrder("A", "C", "D");
    }

    // ===== S01/S02：PERM_MUTEX 资源类型作用域（T-ACCESS-175） =====

    @Test
    @DisplayName("S01 作用域锚：规则选定资源类型——两端都落在该类型的授权上 → 同目标两端同场拒绝")
    void shouldDenyWhenBothEndsOfScopedRuleAreGrantedOnItsResourceType() {
        R2BaselineFixture fx = fixture();
        fx.newType(TYPE_S01, CODE_S01);
        long viewOp = fx.insertOperation(TYPE_S01, "VIEW");
        long updateOp = fx.insertOperation(TYPE_S01, "UPDATE", "VIEW");
        fx.insertScopedPermMutexRule(TYPE_S01, viewOp, updateOp);
        long role = fx.insertRoleRow(R2BaselineFixture.TENANT, "s01");
        long user = fx.insertUserWithRoles(R2BaselineFixture.TENANT, "s01", role);
        long entity = fx.insertResourceRow(TYPE_S01, "r2b-mx-s1");
        fx.insertPermRow(role, TYPE_S01, entity, viewOp, false, null);
        fx.insertPermRow(role, TYPE_S01, entity, updateOp, false, null);

        var single = checkAppService.check(R2BaselineFixture.TENANT, new AuthCheckReq(
            "USER", String.valueOf(user), CODE_S01, "r2b-mx-s1", "VIEW",
            null, null, null, null, null, null, null, Map.of()));

        assertThat(single.allowed()).as("S01：作用域内两端同场 → 拒绝").isFalse();
        assertThat(single.reason()).isEqualTo("PERMISSION_CONFLICT");
    }

    @Test
    @DisplayName("S02 作用域锚：规则选定资源类型——端点操作只出现在其他资源类型的授权行上 → 不同场，放行")
    void shouldAllowWhenRuleEndsAreNotGrantedOnTheScopedResourceType() {
        // 生产写路径落库的授权行 resource_type 恒等于操作所属类型，本例另一端直插为「类型 B 的授权行
        // 携带类型 A 的 UPDATE」——只有规则按 resource_type_value 收窄作用域才放行；
        // 规则若被当成全局规则（列未映射）则两端同场拒绝
        R2BaselineFixture fx = fixture();
        fx.newType(TYPE_S02_A, CODE_S02_A);
        fx.newType(TYPE_S02_B, CODE_S02_B);
        long viewOp = fx.insertOperation(TYPE_S02_A, "VIEW");
        long updateOp = fx.insertOperation(TYPE_S02_A, "UPDATE", "VIEW");
        fx.insertScopedPermMutexRule(TYPE_S02_A, viewOp, updateOp);
        long roleX = fx.insertRoleRow(R2BaselineFixture.TENANT, "s02-x");
        long roleY = fx.insertRoleRow(R2BaselineFixture.TENANT, "s02-y");
        long user = fx.insertUserWithRoles(R2BaselineFixture.TENANT, "s02", roleX, roleY);
        long entityA = fx.insertResourceRow(TYPE_S02_A, "r2b-mx-a2");
        long entityB = fx.insertResourceRow(TYPE_S02_B, "r2b-mx-b2");
        fx.insertPermRow(roleX, TYPE_S02_A, entityA, viewOp, false, null);
        fx.insertPermRow(roleY, TYPE_S02_B, entityB, updateOp, false, null);

        var single = checkAppService.check(R2BaselineFixture.TENANT, new AuthCheckReq(
            "USER", String.valueOf(user), CODE_S02_A, "r2b-mx-a2", "VIEW",
            null, null, null, null, null, null, null, Map.of()));

        assertThat(single.allowed()).as("S02：规则只对所选资源类型上的授权生效 → 另一类型上的端点不算同场").isTrue();
    }

    // ===== 夹具辅助 =====

    /** 链式互斥图：按给定创建序造角色 A/B/C/D（创建序=角色 id 序=规则索引序）；持有用户由调用方按需自建。 */
    private Map<String, Long> seedChainedMutexRoles(R2BaselineFixture fx, long tenantId, String tag,
                                                    String... creationOrder) {
        Map<String, Long> roles = new LinkedHashMap<>();
        for (String label : creationOrder) {
            roles.put(label, fx.insertRoleRow(tenantId, tag + "-" + label.toLowerCase()));
        }
        return roles;
    }

    /**
     * 判定视角的存活角色：经范围与资源执行器读原始授权行（主体解析＝有效角色＋ROLE_MUTEX 双删），
     * 授权行的角色集合即存活集（每个角色在观测类型上各持一条整类授权）。直查数据库，不受快照陈旧影响。
     */
    private Set<Long> judgementRoleIdsOf(long tenantId, long userId) {
        return scopes.listRawFacts(new RawFactsRequest(tenantId, new User(userId),
            ReadMode.FRESH_DB)).facts().stream().map(GrantFact::roleId).collect(Collectors.toSet());
    }

    /** 观测用整类授权行（租户随互斥图——夹具的授权行构造器固定租户 1，这里直插）。 */
    private void grantObservationRow(long tenantId, long roleId, int typeValue, long operationId) {
        jdbc.update("INSERT INTO role_resource_permission "
            + "(tenant_id, abstract_role_id, resource_type, operation_permission_id, scope_all, grant_source) "
            + "VALUES (?, ?, ?, ?, true, 'MANUAL')", tenantId, roleId, typeValue, operationId);
    }

    private static Set<String> labelsOf(Set<Long> roleIds, Map<String, Long> rolesByLabel) {
        return rolesByLabel.entrySet().stream()
            .filter(e -> roleIds.contains(e.getValue()))
            .map(Map.Entry::getKey)
            .collect(Collectors.toSet());
    }
}
