package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher.Decision;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.RouteEntry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_CONTEXT_DEFERRED;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_INLINE;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_MANAGED;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_UNCONDITIONAL;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 操作准入快照本地匹配器测试（T-ACCESS-059 / T-ACCESS-176，契约总册 §25.2 网关本地判定序）。
 * <p>
 * 覆盖 N11（条件不可下发且无其他通过分支→回源）、N12（判定序与分支语义）、
 * N14（多匹配异要求阻断）、N15（同要求去重/无注册拒绝且 ALL 不放行未注册）、
 * N22（schema/模式/时效校验失败→配置故障）。
 * </p>
 * <p>
 * 条件分支按快照协议版本分流。当前协议（{@code schemaVersion = 3}）严格按显式
 * {@code conditionKind} 分流：可下发条件用共享 CEL 运行时在本地求值，求值失败与
 * 畸形输入一律按不通过处理；{@code conditionId} 为空不再是无条件的判据。旧版快照
 * （1、2）没有条件身份字段，按过渡口径带条件候选一律回源。
 * </p>
 */
class InterfaceAdmissionMatcherTest {

    private static final String SERVICE = "example-service";
    private static final AdmissionRequirement REPORT_VIEW = new AdmissionRequirement("REPORT", "VIEW");
    private static final AdmissionRequirement REPORT_EXPORT = new AdmissionRequirement("REPORT", "EXPORT");

    private static final String IP_WHITELIST = "cidrMatch(request.ip, ['10.0.0.0/8'])";
    private static final String IP_BLACKLIST = "!cidrMatch(request.ip, ['10.0.0.0/8'])";
    private static final String OFFICE_HOURS = "request.hour >= 9";

    /** 判定时钟：2026-12-10 02:00（UTC，星期四）。 */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 2, 0);

    private final InterfaceAdmissionMatcher matcher = new InterfaceAdmissionMatcher(
        CelConditionRuntime.create(CelRuntimeOptions.defaults()));

    private Decision match(int schemaVersion, List<OperationCandidateEntry> candidates, String clientIp) {
        return matcher.match(snapshot(schemaVersion, List.of(route("GET", "/api/test", REPORT_VIEW)), candidates),
            SERVICE, "GET", "/api/test", clientIp, NOW);
    }

    private InterfaceAdmissionSnapshotResp snapshot(int schemaVersion,
                                                    List<RouteEntry> routes,
                                                    List<OperationCandidateEntry> candidates) {
        String zone = schemaVersion >= InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION ? "UTC" : null;
        return snapshot(schemaVersion, routes, candidates, zone);
    }

    private InterfaceAdmissionSnapshotResp snapshot(int schemaVersion,
                                                    List<RouteEntry> routes,
                                                    List<OperationCandidateEntry> candidates,
                                                    String conditionTimeZone) {
        return new InterfaceAdmissionSnapshotResp(schemaVersion, 1L,
            new InterfaceAdmissionSnapshotResp.Subject("USER", "10"), SERVICE,
            NOW.minusSeconds(1), NOW.plusSeconds(60), 7L, routes, candidates,
            "OPERATION_ADMISSION", true, conditionTimeZone);
    }

    private static RouteEntry route(String method, String pattern, AdmissionRequirement requirement) {
        return new RouteEntry(method, pattern, requirement);
    }

    private static OperationCandidateEntry candidate(String type, String op, Long conditionId, boolean evaluable,
                                                     String kind, String conditionKind, String expression) {
        return new OperationCandidateEntry(type, op, conditionId, evaluable, kind, conditionKind, expression);
    }

    private static OperationCandidateEntry unconditional(String type, String op, String kind) {
        return candidate(type, op, null, true, kind, CONDITION_UNCONDITIONAL, null);
    }

    /** 公共条件分支（条件 ID 5）；表达式为 null 表示不可下发。 */
    private static OperationCandidateEntry managed(String type, String op, String expression) {
        return candidate(type, op, 5L, expression != null, "INSTANCE", CONDITION_MANAGED, expression);
    }

    /** 授权行内联条件分支（conditionId 为空）；表达式为 null 表示不可下发。 */
    private static OperationCandidateEntry inline(String type, String op, String expression) {
        return candidate(type, op, null, expression != null, "INSTANCE", CONDITION_INLINE, expression);
    }

    private static OperationCandidateEntry contextDeferred(String type, String op) {
        return candidate(type, op, null, false, "CONTEXT_DEFERRED", CONDITION_CONTEXT_DEFERRED, null);
    }

    /** 旧版快照（1、2）的候选形态：没有条件身份字段。 */
    private static OperationCandidateEntry legacy(String type, String op, Long conditionId, boolean evaluable,
                                                  String kind) {
        return candidate(type, op, conditionId, evaluable, kind, null, null);
    }

    @Nested
    class ValidationSequence {

        @Test
        void nullSnapshot_isConfigFault() {
            assertThat(matcher.match(null, SERVICE, "GET", "/api/test", null, NOW))
                .isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void knownSchemaVersions_allAccepted() {
            for (int version : new int[] {
                InterfaceAdmissionSnapshotResp.LEGACY_SCHEMA_VERSION,
                InterfaceAdmissionSnapshotResp.TRANSITIONAL_SCHEMA_VERSION,
                InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION
            }) {
                InterfaceAdmissionSnapshotResp snapshot = snapshot(version,
                    List.of(route("GET", "/api/test", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
                assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/test", null, NOW))
                    .as("schemaVersion=%d", version)
                    .isEqualTo(Decision.ALLOW);
            }
        }

        @Test
        void unknownSchemaVersion_isConfigFault_n22() {
            for (int version : new int[] {0, 4, 99}) {
                InterfaceAdmissionSnapshotResp snapshot = snapshot(version,
                    List.of(route("GET", "/api/test", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
                assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/test", null, NOW))
                    .as("schemaVersion=%d", version)
                    .isEqualTo(Decision.CONFIG_FAULT);
            }
        }

        @Test
        void expiredSnapshot_isConfigFault_notStaleAllow() {
            InterfaceAdmissionSnapshotResp snapshot = new InterfaceAdmissionSnapshotResp(
                InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION, 1L, null, SERVICE,
                NOW.minusSeconds(120), NOW.minusSeconds(60), 0L,
                List.of(route("GET", "/api/test", REPORT_VIEW)),
                List.of(unconditional("REPORT", "VIEW", "ALL")),
                "OPERATION_ADMISSION", true, "UTC");
            assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/test", null, NOW))
                .isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void wrongAuthorizationStage_isConfigFault() {
            InterfaceAdmissionSnapshotResp snapshot = new InterfaceAdmissionSnapshotResp(
                InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION, 1L, null, SERVICE,
                NOW, NOW.plusSeconds(60), 0L,
                List.of(route("GET", "/api/test", REPORT_VIEW)),
                List.of(unconditional("REPORT", "VIEW", "ALL")),
                "LEGACY_API", true, "UTC");
            assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/test", null, NOW))
                .isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void serviceCodeMismatch_isConfigFault() {
            InterfaceAdmissionSnapshotResp snapshot =
                snapshot(InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION,
                    List.of(route("GET", "/api/test", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(matcher.match(snapshot, "other-service", "GET", "/api/test", null, NOW))
                .isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void missingOrInvalidConditionTimeZone_inCurrentVersion_isConfigFault() {
            for (String zone : new String[] {null, "", "  ", "Mars/Olympus"}) {
                InterfaceAdmissionSnapshotResp snapshot = snapshot(
                    InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION,
                    List.of(route("GET", "/api/test", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")),
                    zone);
                assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/test", null, NOW))
                    .as("conditionTimeZone=%s", zone)
                    .isEqualTo(Decision.CONFIG_FAULT);
            }
        }
    }

    @Nested
    class RouteMatching {

        private final int version = InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION;

        @Test
        void unregisteredPath_denied_allDoesNotBypass_n15() {
            InterfaceAdmissionSnapshotResp snapshot =
                snapshot(version, List.of(route("GET", "/api/test", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
            // 未注册路径：即使主体有 ALL 候选也拒绝
            assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/other", null, NOW))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void methodMismatch_denied() {
            InterfaceAdmissionSnapshotResp snapshot =
                snapshot(version, List.of(route("GET", "/api/test", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(matcher.match(snapshot, SERVICE, "POST", "/api/test", null, NOW))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void wildcardPattern_matches() {
            InterfaceAdmissionSnapshotResp snapshot =
                snapshot(version, List.of(route("GET", "/api/reports/**", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/reports/123", null, NOW))
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void sameRequirementDeduped_multiMatch_n15() {
            InterfaceAdmissionSnapshotResp snapshot =
                snapshot(version, List.of(route("GET", "/api/reports/**", REPORT_VIEW),
                        route("GET", "/api/reports/export", REPORT_VIEW)),
                    List.of(unconditional("REPORT", "VIEW", "ALL")));
            // 多匹配同要求：去重为一个要求，正常判定
            assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/reports/export", null, NOW))
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void ambiguousRequirement_configFault_n14() {
            InterfaceAdmissionSnapshotResp snapshot =
                snapshot(version, List.of(route("GET", "/api/reports/**", REPORT_VIEW),
                        route("GET", "/api/reports/export", REPORT_EXPORT)),
                    List.of(unconditional("REPORT", "VIEW", "ALL"),
                        unconditional("REPORT", "EXPORT", "ALL")));
            // 多匹配异要求：配置故障阻断——不能因用户只有 VIEW 就漏掉 EXPORT 规则挑较弱者
            assertThat(matcher.match(snapshot, SERVICE, "GET", "/api/reports/export", null, NOW))
                .isEqualTo(Decision.CONFIG_FAULT);
        }
    }

    @Nested
    class CandidateBranches {

        private final int version = InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION;

        @Test
        void unconditionalCandidate_allows() {
            assertThat(match(version, List.of(unconditional("REPORT", "VIEW", "ALL")), null))
                .isEqualTo(Decision.ALLOW);
            assertThat(match(version, List.of(unconditional("REPORT", "VIEW", "INSTANCE")), null))
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void otherRequirementCandidates_ignored() {
            InterfaceAdmissionSnapshotResp snapshot = snapshot(version,
                List.of(route("GET", "/api/test", REPORT_VIEW), route("POST", "/api/export", REPORT_EXPORT)),
                List.of(unconditional("REPORT", "VIEW", "ALL")));
            // 要求 EXPORT 的路由未命中；VIEW 候选不串用
            assertThat(matcher.match(snapshot, SERVICE, "POST", "/api/export", null, NOW))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void managedCondition_evaluatedLocally_whenPushable() {
            // 公共条件（只引用 request.*）：网关用共享运行时本地求值，通过放行、不通过拒绝，都不回源
            assertThat(match(version, List.of(managed("REPORT", "VIEW", IP_WHITELIST)), "10.1.2.3"))
                .isEqualTo(Decision.ALLOW);
            assertThat(match(version, List.of(managed("REPORT", "VIEW", IP_WHITELIST)), "192.168.1.1"))
                .isEqualTo(Decision.DENY);
            assertThat(match(version, List.of(managed("REPORT", "VIEW", OFFICE_HOURS)), null))
                .as("02:00 不在办公时间")
                .isEqualTo(Decision.DENY);
        }

        @Test
        void inlineCondition_evaluatedLocally_whenPushable() {
            // 授权行内联条件：与公共条件同一套本地求值
            assertThat(match(version, List.of(inline("REPORT", "VIEW", "request.hour < 9")), null))
                .isEqualTo(Decision.ALLOW);
            assertThat(match(version, List.of(inline("REPORT", "VIEW", IP_BLACKLIST)), "10.1.2.3"))
                .as("黑名单网段内的地址")
                .isEqualTo(Decision.DENY);
            assertThat(match(version, List.of(inline("REPORT", "VIEW", IP_BLACKLIST)), "192.168.1.1"))
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void timeVariables_boundFromDecisionClockAndSnapshotConditionZone() {
            String moment = "request.date == '2026-12-10' && request.time == '02:00' && request.dayOfWeek == 4";
            assertThat(match(version, List.of(inline("REPORT", "VIEW", moment)), null))
                .as("判定时钟按快照里的 UTC 条件时区换算")
                .isEqualTo(Decision.ALLOW);

            // 同一时刻（UTC 02:00）在 Asia/Shanghai 是 10:00：同一个匹配器按快照单源下发的条件时区换算
            InterfaceAdmissionSnapshotResp utcOfficeHours = snapshot(version,
                List.of(route("GET", "/api/test", REPORT_VIEW)), List.of(inline("REPORT", "VIEW", OFFICE_HOURS)),
                "UTC");
            InterfaceAdmissionSnapshotResp shanghaiOfficeHours = snapshot(version,
                List.of(route("GET", "/api/test", REPORT_VIEW)), List.of(inline("REPORT", "VIEW", OFFICE_HOURS)),
                "Asia/Shanghai");
            assertThat(matcher.match(utcOfficeHours, SERVICE, "GET", "/api/test", null, NOW))
                .as("快照时区 UTC 下 02:00 不在办公时间")
                .isEqualTo(Decision.DENY);
            assertThat(matcher.match(shanghaiOfficeHours, SERVICE, "GET", "/api/test", null, NOW))
                .as("快照时区 Asia/Shanghai 下 10:00 在办公时间")
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void nonPushableCondition_fallsBack_n11() {
            // 引用主体/资源变量的条件不带文本：不可本地评估 → 回源在线判定（不因缺文本变成无条件放行/拒绝）
            assertThat(match(version, List.of(managed("REPORT", "VIEW", null)), null))
                .isEqualTo(Decision.FALLBACK);
            assertThat(match(version, List.of(inline("REPORT", "VIEW", null)), null))
                .isEqualTo(Decision.FALLBACK);
            assertThat(match(version, List.of(inline("REPORT", "VIEW", "  ")), null))
                .as("空白表达式等同不带文本")
                .isEqualTo(Decision.FALLBACK);
        }

        @Test
        void nullConditionId_neverTakenAsUnconditional() {
            // 回归锁：内联条件的 conditionId 为空——不得因 conditionId 为空被当成无条件分支放行
            assertThat(match(version, List.of(inline("REPORT", "VIEW", IP_WHITELIST)), "192.168.1.1"))
                .as("条件在本地求值不通过")
                .isEqualTo(Decision.DENY);
            assertThat(match(version, List.of(inline("REPORT", "VIEW", null)), null))
                .as("不可下发的内联条件回源")
                .isEqualTo(Decision.FALLBACK);
        }

        @Test
        void contextDeferred_fallsBack_notTreatedAsMain() {
            assertThat(match(version, List.of(contextDeferred("REPORT", "VIEW")), null))
                .isEqualTo(Decision.FALLBACK);
            // 候选类别是上下文子行时，即使条件身份误标成无条件也不放行（父运行时判定归在线/业务）
            OperationCandidateEntry mislabeled = candidate("REPORT", "VIEW", null, true, "CONTEXT_DEFERRED",
                CONDITION_UNCONDITIONAL, null);
            assertThat(match(version, List.of(mislabeled), null)).isEqualTo(Decision.FALLBACK);
            // 也不携带条件文本做本地求值：即使文本可下发且本可通过，仍交回源（父运行时上下文只有在线/业务有）
            OperationCandidateEntry withExpression = candidate("REPORT", "VIEW", null, true, "CONTEXT_DEFERRED",
                CONDITION_INLINE, IP_WHITELIST);
            assertThat(match(version, List.of(withExpression), "10.1.2.3")).isEqualTo(Decision.FALLBACK);
        }

        @Test
        void unconditionalWithUnknownCandidateKind_fallsBack() {
            // 候选类别缺失或未知时不按主授权放行，交回源判定
            assertThat(match(version, List.of(unconditional("REPORT", "VIEW", null)), null))
                .isEqualTo(Decision.FALLBACK);
            assertThat(match(version, List.of(unconditional("REPORT", "VIEW", "FUTURE_KIND")), null))
                .isEqualTo(Decision.FALLBACK);
        }

        @Test
        void missingOrUnknownConditionKind_isConfigFault() {
            for (String conditionKind : new java.lang.String[] {null, "", "WHATEVER"}) {
                OperationCandidateEntry candidate =
                    candidate("REPORT", "VIEW", null, true, "ALL", conditionKind, null);
                assertThat(match(version, List.of(candidate), null))
                    .as("conditionKind=%s", conditionKind)
                    .isEqualTo(Decision.CONFIG_FAULT);
            }
        }

        @Test
        void unconditionalPlusFailingCondition_allows() {
            // 一条分支本地求值不通过不改变另一条无条件来源的结论（OR 分支独立保留）
            assertThat(match(version, List.of(
                managed("REPORT", "VIEW", IP_WHITELIST), unconditional("REPORT", "VIEW", "INSTANCE")),
                "192.168.1.1"))
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void failingConditionPlusNonPushable_fallsBack() {
            // 本地求值不通过的分支已被排除，剩下不可本地评估的分支仍须回源
            assertThat(match(version, List.of(
                inline("REPORT", "VIEW", IP_WHITELIST), inline("REPORT", "VIEW", null)), "192.168.1.1"))
                .isEqualTo(Decision.FALLBACK);
        }

        @Test
        void noCandidates_denied() {
            assertThat(match(version, List.of(), null)).isEqualTo(Decision.DENY);
        }

        @Test
        void malformedIp_failsClosed() {
            // 畸形客户端地址：白名单与黑名单都不通过（与 access-service 在线判定同一口径）
            assertThat(match(version, List.of(managed("REPORT", "VIEW", IP_WHITELIST)), "not-an-ip"))
                .isEqualTo(Decision.DENY);
            assertThat(match(version, List.of(managed("REPORT", "VIEW", IP_BLACKLIST)), "not-an-ip"))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void missingClientIp_failsClosed() {
            // 没有客户端地址时 request.ip 未绑定：引用它的条件求值失败，按不通过处理
            assertThat(match(version, List.of(managed("REPORT", "VIEW", IP_BLACKLIST)), null))
                .as("黑名单条件不得因地址缺失而通过")
                .isEqualTo(Decision.DENY);
        }

        @Test
        void evaluationError_failsClosed() {
            assertThat(match(version, List.of(inline("REPORT", "VIEW", "1 / 0 == 1")), null))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void unboundSubjectVariable_failsClosed() {
            // 网关不绑定主体与资源变量：误下发的这类条件求值失败，不得放行
            assertThat(match(version, List.of(inline("REPORT", "VIEW", "subject.attrs.level == 'vip'")), null))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void notCompilableExpression_fallsBack() {
            // 传输损坏等导致条件文本无法编译：不可本地评估 → 回源在线判定
            assertThat(match(version, List.of(managed("REPORT", "VIEW", "this is not cel (")), null))
                .isEqualTo(Decision.FALLBACK);
        }

        @Test
        void overComplexExpression_fallsBack() {
            // 超过表达式长度上限（4096 码点）同样无法编译：回源
            String overLong = "'" + "a".repeat(5000) + "' == 'x'";
            assertThat(match(version, List.of(inline("REPORT", "VIEW", overLong)), null))
                .isEqualTo(Decision.FALLBACK);
        }
    }

    /** 旧版快照（1、2）没有条件身份字段：按过渡口径识别，带条件候选一律回源。 */
    @Nested
    class LegacySchemaVersions {

        private final int[] versions = {
            InterfaceAdmissionSnapshotResp.LEGACY_SCHEMA_VERSION,
            InterfaceAdmissionSnapshotResp.TRANSITIONAL_SCHEMA_VERSION
        };

        @Test
        void unconditionalBranch_allows() {
            for (int version : versions) {
                for (String kind : List.of("ALL", "INSTANCE")) {
                    assertThat(match(version, List.of(legacy("REPORT", "VIEW", null, true, kind)), null))
                        .as("schemaVersion=%d kind=%s", version, kind)
                        .isEqualTo(Decision.ALLOW);
                }
            }
        }

        @Test
        void nullConditionIdWithoutEvaluableFlag_fallsBack() {
            // 内联条件的 conditionId 同样为空：旧版快照只有 gatewayEvaluable 能把它与无条件分支区分开
            for (int version : versions) {
                for (String kind : List.of("ALL", "INSTANCE", "CONTEXT_DEFERRED")) {
                    assertThat(match(version, List.of(legacy("REPORT", "VIEW", null, false, kind)), null))
                        .as("schemaVersion=%d kind=%s", version, kind)
                        .isEqualTo(Decision.FALLBACK);
                }
            }
        }

        @Test
        void contextDeferredCandidate_notTakenAsUnconditional_evenIfFlaggedEvaluable() {
            // 旧版过渡口径的无条件判据明确排除上下文子行：conditionId 为空且 gatewayEvaluable=true 也回源
            for (int version : versions) {
                assertThat(match(version, List.of(legacy("REPORT", "VIEW", null, true, "CONTEXT_DEFERRED")), null))
                    .as("schemaVersion=%d", version)
                    .isEqualTo(Decision.FALLBACK);
            }
        }

        @Test
        void publicCondition_fallsBack_regardlessOfEvaluableFlag() {
            for (int version : versions) {
                for (boolean evaluable : new boolean[] {false, true}) {
                    assertThat(match(version, List.of(legacy("REPORT", "VIEW", 5L, evaluable, "INSTANCE")), null))
                        .as("schemaVersion=%d gatewayEvaluable=%s", version, evaluable)
                        .isEqualTo(Decision.FALLBACK);
                }
            }
        }

        @Test
        void unknownCandidateKind_fallsBack_inLegacyVersionsToo() {
            for (int version : versions) {
                assertThat(match(version, List.of(legacy("REPORT", "VIEW", null, true, null)), null))
                    .as("schemaVersion=%d kind=null", version)
                    .isEqualTo(Decision.FALLBACK);
                assertThat(match(version, List.of(legacy("REPORT", "VIEW", null, true, "FUTURE_KIND")), null))
                    .as("schemaVersion=%d kind=FUTURE_KIND", version)
                    .isEqualTo(Decision.FALLBACK);
            }
        }

        @Test
        void interpretation_followsSchemaVersion_notStrayConditionFields() {
            // 旧版快照即使夹带条件身份字段也不按当前协议解读：带条件的旧形态候选不会被误放行
            for (int version : versions) {
                OperationCandidateEntry stray = candidate("REPORT", "VIEW", 5L, false, "INSTANCE",
                    CONDITION_UNCONDITIONAL, null);
                assertThat(match(version, List.of(stray), null))
                    .as("schemaVersion=%d", version)
                    .isEqualTo(Decision.FALLBACK);
            }
        }
    }
}
