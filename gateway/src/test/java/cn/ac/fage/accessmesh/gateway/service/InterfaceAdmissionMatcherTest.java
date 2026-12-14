package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.gateway.cache.AdmissionRoutesSnapshot;
import cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher.Decision;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.List;

import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_CONTEXT_DEFERRED;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_INLINE;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_MANAGED;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_UNCONDITIONAL;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 操作准入本地匹配器测试（T-ACCESS-059 / T-ACCESS-176 / T-ACCESS-181，契约总册 §25.2 网关本地判定序）。
 * <p>
 * 覆盖 N11（条件不可下发且无其他通过分支→回源）、N12（判定序与分支语义）、
 * N14（精确与通配多匹配异要求阻断）、N15（同要求去重/无注册拒绝且 ALL 不放行未注册）、
 * N22（两层各自的 schema/时效校验失败→配置故障）。
 * </p>
 * <p>
 * 两层快照同协议版本（{@code schemaVersion = 4}）：候选按显式 {@code conditionKind} 分流，可下发条件用
 * 共享 CEL 运行时在本地求值，求值失败与畸形输入一律按不通过处理；{@code conditionId} 为空不再是无条件的判据。
 * 拆分前的合并快照版本（1 至 3）不再被识别。
 * </p>
 */
class InterfaceAdmissionMatcherTest {

    private static final String SERVICE = "example-service";
    /** 请求租户；两层快照夹具都按这个租户构建。 */
    private static final Long TENANT = 1L;
    private static final String SUBJECT_TYPE = "USER";
    private static final String SUBJECT_EXTERNAL_ID = "10";
    private static final AdmissionRequirement REPORT_VIEW = new AdmissionRequirement("REPORT", "VIEW");
    private static final AdmissionRequirement REPORT_EXPORT = new AdmissionRequirement("REPORT", "EXPORT");

    private static final String IP_WHITELIST = "cidrMatch(request.ip, ['10.0.0.0/8'])";
    private static final String IP_BLACKLIST = "!cidrMatch(request.ip, ['10.0.0.0/8'])";
    private static final String OFFICE_HOURS = "request.hour >= 9";

    /** 判定时钟：2026-12-10 02:00（UTC，星期四）。 */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 2, 0);

    private final InterfaceAdmissionMatcher matcher = new InterfaceAdmissionMatcher(
        CelConditionRuntime.create(CelRuntimeOptions.defaults()));

    private Decision match(List<OperationCandidateEntry> candidates, String clientIp) {
        return matcher.match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), candidates(candidates),
            TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET", "/api/test", clientIp, NOW);
    }

    private static AdmissionRoutesSnapshot routes(List<RouteEntry> routes) {
        return routes(InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, routes);
    }

    private static AdmissionRoutesSnapshot routes(int schemaVersion, List<RouteEntry> routes) {
        return AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(schemaVersion, 1L, SERVICE,
            NOW.minusSeconds(1), NOW.plusSeconds(60), 7L, routes, "OPERATION_ADMISSION"));
    }

    private static InterfaceAdmissionCandidatesResp candidates(List<OperationCandidateEntry> candidates) {
        return candidates(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, candidates);
    }

    private static InterfaceAdmissionCandidatesResp candidates(int schemaVersion,
                                                               List<OperationCandidateEntry> candidates) {
        return new InterfaceAdmissionCandidatesResp(schemaVersion, 1L,
            new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
            NOW.minusSeconds(1), NOW.plusSeconds(60), candidates, "OPERATION_ADMISSION", true, "UTC");
    }

    private Decision match(AdmissionRoutesSnapshot routes, InterfaceAdmissionCandidatesResp candidates) {
        return matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET", "/api/test", null,
            NOW);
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

    @Nested
    class ValidationSequence {

        @Test
        void missingLayer_isConfigFault() {
            assertThat(matcher.match(null, candidates(List.of(unconditional("REPORT", "VIEW", "ALL"))),
                TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET", "/api/test", null, NOW))
                .as("路由表层缺失").isEqualTo(Decision.CONFIG_FAULT);
            assertThat(matcher.match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), null,
                TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET", "/api/test", null, NOW))
                .as("候选层缺失").isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void currentSchemaVersion_isAccepted() {
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))),
                candidates(List.of(unconditional("REPORT", "VIEW", "ALL"))))).isEqualTo(Decision.ALLOW);
        }

        @ParameterizedTest(name = "schemaVersion={0}")
        @ValueSource(ints = {0, 1, 2, 3, 5, 99})
        void unknownSchemaVersionOnEitherLayer_isConfigFault_n22(int version) {
            // 1 至 3 是拆分前的合并快照，版本号不复用：网关只认两层协议的当前版本
            assertThat(match(routes(version, List.of(route("GET", "/api/test", REPORT_VIEW))),
                candidates(List.of(unconditional("REPORT", "VIEW", "ALL")))))
                .as("路由表 schemaVersion=%d", version).isEqualTo(Decision.CONFIG_FAULT);
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))),
                candidates(version, List.of(unconditional("REPORT", "VIEW", "ALL")))))
                .as("候选 schemaVersion=%d", version).isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void expiredLayer_isConfigFault_notStaleAllow() {
            AdmissionRoutesSnapshot expiredRoutes = AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(
                InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, 1L, SERVICE,
                NOW.minusSeconds(120), NOW.minusSeconds(60), 0L, List.of(route("GET", "/api/test", REPORT_VIEW)),
                "OPERATION_ADMISSION"));
            assertThat(match(expiredRoutes, candidates(List.of(unconditional("REPORT", "VIEW", "ALL")))))
                .as("路由表已过期").isEqualTo(Decision.CONFIG_FAULT);

            InterfaceAdmissionCandidatesResp expiredCandidates = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                NOW.minusSeconds(120), NOW.minusSeconds(60), List.of(unconditional("REPORT", "VIEW", "ALL")),
                "OPERATION_ADMISSION", true, "UTC");
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), expiredCandidates))
                .as("候选已过期").isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void missingExpiryOnEitherLayer_isConfigFault() {
            AdmissionRoutesSnapshot noExpiryRoutes = AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(
                InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, 1L, SERVICE, NOW, null, 0L,
                List.of(route("GET", "/api/test", REPORT_VIEW)), "OPERATION_ADMISSION"));
            assertThat(match(noExpiryRoutes, candidates(List.of(unconditional("REPORT", "VIEW", "ALL")))))
                .as("路由表缺时效").isEqualTo(Decision.CONFIG_FAULT);

            InterfaceAdmissionCandidatesResp noExpiry = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                NOW, null, List.of(unconditional("REPORT", "VIEW", "ALL")), "OPERATION_ADMISSION", true, "UTC");
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), noExpiry))
                .as("候选缺时效").isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void wrongAuthorizationStageOnEitherLayer_isConfigFault() {
            assertThat(match(AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(
                InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, 1L, SERVICE, NOW, NOW.plusSeconds(60), 0L,
                List.of(route("GET", "/api/test", REPORT_VIEW)), "LEGACY_API")),
                candidates(List.of(unconditional("REPORT", "VIEW", "ALL"))))).isEqualTo(Decision.CONFIG_FAULT);
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))),
                new InterfaceAdmissionCandidatesResp(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                    new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                    NOW, NOW.plusSeconds(60), List.of(unconditional("REPORT", "VIEW", "ALL")), "LEGACY_API", true,
                    "UTC")))
                .isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void serviceCodeMismatchOnEitherLayer_isConfigFault() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/test", REPORT_VIEW)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));

            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, "other-service", "GET",
                "/api/test", null, NOW)).isEqualTo(Decision.CONFIG_FAULT);

            InterfaceAdmissionCandidatesResp otherService = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), "other-service",
                NOW, NOW.plusSeconds(60), List.of(unconditional("REPORT", "VIEW", "ALL")), "OPERATION_ADMISSION",
                true, "UTC");
            assertThat(match(routes, otherService)).isEqualTo(Decision.CONFIG_FAULT);
        }

        /** 两层各自缓存：快照必须属于当前请求的租户——缓存键串档时不得按别的租户的配置判定。 */
        @ParameterizedTest(name = "快照里的 tenantId={0}")
        @NullSource
        @ValueSource(longs = 2L)
        void snapshotsOfAnotherTenant_isConfigFault(Long snapshotTenant) {
            AdmissionRoutesSnapshot foreignRoutes = AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(
                InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, snapshotTenant, SERVICE, NOW.minusSeconds(1),
                NOW.plusSeconds(60), 0L, List.of(route("GET", "/api/test", REPORT_VIEW)), "OPERATION_ADMISSION"));
            assertThat(match(foreignRoutes, candidates(List.of(unconditional("REPORT", "VIEW", "ALL")))))
                .as("路由表不属于请求租户").isEqualTo(Decision.CONFIG_FAULT);

            InterfaceAdmissionCandidatesResp foreignCandidates = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, snapshotTenant,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                NOW.minusSeconds(1), NOW.plusSeconds(60), List.of(unconditional("REPORT", "VIEW", "ALL")),
                "OPERATION_ADMISSION", true, "UTC");
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), foreignCandidates))
                .as("候选不属于请求租户").isEqualTo(Decision.CONFIG_FAULT);
        }

        /** 两层各自缓存：候选层必须属于当前请求的主体——别的主体/类型的候选不得被当成该用户的。 */
        @Test
        void candidatesOfAnotherSubject_isConfigFault() {
            List<String[]> foreigners = List.of(new String[] {"USER", "11"}, new String[] {"LOCAL_USER", "10"},
                new String[] {null, "10"}, new String[] {"USER", null});
            for (String[] foreign : foreigners) {
                InterfaceAdmissionCandidatesResp foreignCandidates = new InterfaceAdmissionCandidatesResp(
                    InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                    new InterfaceAdmissionCandidatesResp.Subject(foreign[0], foreign[1]),
                    SERVICE, NOW, NOW.plusSeconds(60), List.of(unconditional("REPORT", "VIEW", "ALL")),
                    "OPERATION_ADMISSION", true, "UTC");

                assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), foreignCandidates))
                    .as("subject=%s:%s", foreign[0], foreign[1]).isEqualTo(Decision.CONFIG_FAULT);
            }
        }

        @Test
        void missingSubject_isConfigFault() {
            InterfaceAdmissionCandidatesResp noSubject = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L, null, SERVICE, NOW, NOW.plusSeconds(60),
                List.of(unconditional("REPORT", "VIEW", "ALL")), "OPERATION_ADMISSION", true, "UTC");

            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), noSubject))
                .isEqualTo(Decision.CONFIG_FAULT);
        }

        @ParameterizedTest(name = "conditionTimeZone={0}")
        @NullAndEmptySource
        @ValueSource(strings = {"  ", "Mars/Olympus"})
        void missingOrInvalidConditionTimeZone_isConfigFault(String zone) {
            InterfaceAdmissionCandidatesResp candidates = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                NOW, NOW.plusSeconds(60), List.of(unconditional("REPORT", "VIEW", "ALL")), "OPERATION_ADMISSION",
                true, zone);

            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), candidates))
                .isEqualTo(Decision.CONFIG_FAULT);
        }
    }

    @Nested
    class RouteMatching {

        @Test
        void unregisteredPath_denied_allDoesNotBypass_n15() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/test", REPORT_VIEW)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            // 未注册路径：即使主体有 ALL 候选也拒绝
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                "/api/other", null, NOW)).isEqualTo(Decision.DENY);
        }

        @Test
        void methodMismatch_denied() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/test", REPORT_VIEW)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "POST",
                "/api/test", null, NOW)).isEqualTo(Decision.DENY);
        }

        @Test
        void methodIsCaseInsensitive() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("get", "/api/test", REPORT_VIEW)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                "/api/test", null, NOW)).isEqualTo(Decision.ALLOW);
        }

        @Test
        void trailingDoubleStarPattern_matchesBasePathAndChildren() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/reports/**", REPORT_VIEW)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            for (String path : List.of("/api/reports", "/api/reports/123", "/api/reports/123/details")) {
                assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                    path, null, NOW)).as(path).isEqualTo(Decision.ALLOW);
            }
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                "/api/reportx", null, NOW)).isEqualTo(Decision.DENY);
        }

        @Test
        void sameRequirementDeduped_multiMatch_n15() {
            // 多匹配同要求（精确与通配同时命中）：去重为一个要求，正常判定
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/reports/**", REPORT_VIEW),
                route("GET", "/api/reports/export", REPORT_VIEW)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                "/api/reports/export", null, NOW)).isEqualTo(Decision.ALLOW);
        }

        @Test
        void ambiguousRequirement_configFault_n14() {
            // 精确与 PathPattern 混合多匹配异要求：配置故障阻断——不能因用户只有 VIEW 就漏掉 EXPORT 规则挑较弱者
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/reports/**", REPORT_VIEW),
                route("GET", "/api/reports/export", REPORT_EXPORT)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL"),
                unconditional("REPORT", "EXPORT", "ALL")));
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                "/api/reports/export", null, NOW)).isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void twoWildcardMatchesWithDifferentRequirements_configFault() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/**", REPORT_VIEW),
                route("GET", "/api/reports/**", REPORT_EXPORT)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL"),
                unconditional("REPORT", "EXPORT", "ALL")));
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "GET",
                "/api/reports/export", null, NOW)).isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void emptyRoutesTable_neverMatches() {
            AdmissionRoutesSnapshot routes = routes(List.of());
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            assertThat(match(routes, candidates)).as("停用/未登记服务的空路由表").isEqualTo(Decision.DENY);
        }
    }

    @Nested
    class CandidateBranches {

        @Test
        void unconditionalCandidate_allows() {
            assertThat(match(List.of(unconditional("REPORT", "VIEW", "ALL")), null)).isEqualTo(Decision.ALLOW);
            assertThat(match(List.of(unconditional("REPORT", "VIEW", "INSTANCE")), null)).isEqualTo(Decision.ALLOW);
        }

        @Test
        void otherRequirementCandidates_ignored() {
            AdmissionRoutesSnapshot routes = routes(List.of(route("GET", "/api/test", REPORT_VIEW),
                route("POST", "/api/export", REPORT_EXPORT)));
            InterfaceAdmissionCandidatesResp candidates = candidates(List.of(unconditional("REPORT", "VIEW", "ALL")));
            // 要求 EXPORT 的路由未命中；VIEW 候选不串用
            assertThat(matcher.match(routes, candidates, TENANT, SUBJECT_TYPE, SUBJECT_EXTERNAL_ID, SERVICE, "POST",
                "/api/export", null, NOW)).isEqualTo(Decision.DENY);
        }

        @Test
        void managedCondition_evaluatedLocally_whenPushable() {
            // 公共条件（只引用 request.*）：网关用共享运行时本地求值，通过放行、不通过拒绝，都不回源
            assertThat(match(List.of(managed("REPORT", "VIEW", IP_WHITELIST)), "10.1.2.3")).isEqualTo(Decision.ALLOW);
            assertThat(match(List.of(managed("REPORT", "VIEW", IP_WHITELIST)), "192.168.1.1"))
                .isEqualTo(Decision.DENY);
            assertThat(match(List.of(managed("REPORT", "VIEW", OFFICE_HOURS)), null))
                .as("02:00 不在办公时间").isEqualTo(Decision.DENY);
        }

        @Test
        void inlineCondition_evaluatedLocally_whenPushable() {
            // 授权行内联条件：与公共条件同一套本地求值
            assertThat(match(List.of(inline("REPORT", "VIEW", "request.hour < 9")), null)).isEqualTo(Decision.ALLOW);
            assertThat(match(List.of(inline("REPORT", "VIEW", IP_BLACKLIST)), "10.1.2.3"))
                .as("黑名单网段内的地址").isEqualTo(Decision.DENY);
            assertThat(match(List.of(inline("REPORT", "VIEW", IP_BLACKLIST)), "192.168.1.1"))
                .isEqualTo(Decision.ALLOW);
        }

        @Test
        void timeVariables_boundFromDecisionClockAndSnapshotConditionZone() {
            String moment = "request.date == '2026-12-10' && request.time == '02:00' && request.dayOfWeek == 4";
            assertThat(match(List.of(inline("REPORT", "VIEW", moment)), null))
                .as("判定时钟按快照里的 UTC 条件时区换算").isEqualTo(Decision.ALLOW);

            // 同一时刻（UTC 02:00）在 Asia/Shanghai 是 10:00：同一个匹配器按快照单源下发的条件时区换算
            InterfaceAdmissionCandidatesResp shanghaiOfficeHours = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                NOW.minusSeconds(1), NOW.plusSeconds(60), List.of(inline("REPORT", "VIEW", OFFICE_HOURS)),
                "OPERATION_ADMISSION", true, "Asia/Shanghai");
            assertThat(match(List.of(inline("REPORT", "VIEW", OFFICE_HOURS)), null))
                .as("快照时区 UTC 下 02:00 不在办公时间").isEqualTo(Decision.DENY);
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), shanghaiOfficeHours))
                .as("快照时区 Asia/Shanghai 下 10:00 在办公时间").isEqualTo(Decision.ALLOW);
        }

        @Test
        void nonPushableCondition_fallsBack_n11() {
            // 引用主体/资源变量的条件不带文本：不可本地评估 → 回源在线判定（不因缺文本变成无条件放行/拒绝）
            assertThat(match(List.of(managed("REPORT", "VIEW", null)), null)).isEqualTo(Decision.FALLBACK);
            assertThat(match(List.of(inline("REPORT", "VIEW", null)), null)).isEqualTo(Decision.FALLBACK);
            assertThat(match(List.of(inline("REPORT", "VIEW", "  ")), null))
                .as("空白表达式等同不带文本").isEqualTo(Decision.FALLBACK);
        }

        @Test
        void nullConditionId_neverTakenAsUnconditional() {
            // 回归锁：内联条件的 conditionId 为空——不得因 conditionId 为空被当成无条件分支放行
            assertThat(match(List.of(inline("REPORT", "VIEW", IP_WHITELIST)), "192.168.1.1"))
                .as("条件在本地求值不通过").isEqualTo(Decision.DENY);
            assertThat(match(List.of(inline("REPORT", "VIEW", null)), null))
                .as("不可下发的内联条件回源").isEqualTo(Decision.FALLBACK);
        }

        @Test
        void contextDeferred_fallsBack_notTreatedAsMain() {
            assertThat(match(List.of(contextDeferred("REPORT", "VIEW")), null)).isEqualTo(Decision.FALLBACK);
            // 候选类别是上下文子行时，即使条件身份误标成无条件也不放行（父运行时判定归在线/业务）
            OperationCandidateEntry mislabeled = candidate("REPORT", "VIEW", null, true, "CONTEXT_DEFERRED",
                CONDITION_UNCONDITIONAL, null);
            assertThat(match(List.of(mislabeled), null)).isEqualTo(Decision.FALLBACK);
            // 也不携带条件文本做本地求值：即使文本可下发且本可通过，仍交回源（父运行时上下文只有在线/业务有）
            OperationCandidateEntry withExpression = candidate("REPORT", "VIEW", null, true, "CONTEXT_DEFERRED",
                CONDITION_INLINE, IP_WHITELIST);
            assertThat(match(List.of(withExpression), "10.1.2.3")).isEqualTo(Decision.FALLBACK);
        }

        @Test
        void unconditionalWithUnknownCandidateKind_fallsBack() {
            // 候选类别缺失或未知时不按主授权放行，交回源判定
            assertThat(match(List.of(unconditional("REPORT", "VIEW", null)), null)).isEqualTo(Decision.FALLBACK);
            assertThat(match(List.of(unconditional("REPORT", "VIEW", "FUTURE_KIND")), null))
                .isEqualTo(Decision.FALLBACK);
        }

        @ParameterizedTest(name = "conditionKind={0}")
        @NullAndEmptySource
        @ValueSource(strings = "WHATEVER")
        void missingOrUnknownConditionKind_isConfigFault(String conditionKind) {
            OperationCandidateEntry candidate = candidate("REPORT", "VIEW", null, true, "ALL", conditionKind, null);
            assertThat(match(List.of(candidate), null)).isEqualTo(Decision.CONFIG_FAULT);
        }

        @Test
        void unconditionalPlusFailingCondition_allows() {
            // 一条分支本地求值不通过不改变另一条无条件来源的结论（OR 分支独立保留）
            assertThat(match(List.of(managed("REPORT", "VIEW", IP_WHITELIST),
                unconditional("REPORT", "VIEW", "INSTANCE")), "192.168.1.1")).isEqualTo(Decision.ALLOW);
        }

        @Test
        void failingConditionPlusNonPushable_fallsBack() {
            // 本地求值不通过的分支已被排除，剩下不可本地评估的分支仍须回源
            assertThat(match(List.of(inline("REPORT", "VIEW", IP_WHITELIST), inline("REPORT", "VIEW", null)),
                "192.168.1.1")).isEqualTo(Decision.FALLBACK);
        }

        @Test
        void noCandidates_denied() {
            assertThat(match(List.of(), null)).isEqualTo(Decision.DENY);
        }

        @Test
        void nullCandidateList_denied() {
            InterfaceAdmissionCandidatesResp noList = new InterfaceAdmissionCandidatesResp(
                InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
                new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE, SUBJECT_EXTERNAL_ID), SERVICE,
                NOW.minusSeconds(1), NOW.plusSeconds(60), null, "OPERATION_ADMISSION", true, "UTC");
            assertThat(match(routes(List.of(route("GET", "/api/test", REPORT_VIEW))), noList))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void malformedIp_failsClosed() {
            // 畸形客户端地址：白名单与黑名单都不通过（与 access-service 在线判定同一口径）
            assertThat(match(List.of(managed("REPORT", "VIEW", IP_WHITELIST)), "not-an-ip"))
                .isEqualTo(Decision.DENY);
            assertThat(match(List.of(managed("REPORT", "VIEW", IP_BLACKLIST)), "not-an-ip"))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void missingClientIp_failsClosed() {
            // 没有客户端地址时 request.ip 未绑定：引用它的条件求值失败，按不通过处理
            assertThat(match(List.of(managed("REPORT", "VIEW", IP_BLACKLIST)), null))
                .as("黑名单条件不得因地址缺失而通过").isEqualTo(Decision.DENY);
        }

        @Test
        void evaluationError_failsClosed() {
            assertThat(match(List.of(inline("REPORT", "VIEW", "1 / 0 == 1")), null)).isEqualTo(Decision.DENY);
        }

        @Test
        void unboundSubjectVariable_failsClosed() {
            // 网关不绑定主体与资源变量：误下发的这类条件求值失败，不得放行
            assertThat(match(List.of(inline("REPORT", "VIEW", "subject.attrs.level == 'vip'")), null))
                .isEqualTo(Decision.DENY);
        }

        @Test
        void notCompilableExpression_fallsBack() {
            // 传输损坏等导致条件文本无法编译：不可本地评估 → 回源在线判定
            assertThat(match(List.of(managed("REPORT", "VIEW", "this is not cel (")), null))
                .isEqualTo(Decision.FALLBACK);
        }

        @Test
        void overComplexExpression_fallsBack() {
            // 超过表达式长度上限（4096 码点）同样无法编译：回源
            String overLong = "'" + "a".repeat(5000) + "' == 'x'";
            assertThat(match(List.of(inline("REPORT", "VIEW", overLong)), null)).isEqualTo(Decision.FALLBACK);
        }
    }
}
