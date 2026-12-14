package cn.ac.fage.accessmesh.perm.common.admission;

import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 准入路由表的行为锁（T-ACCESS-181）。
 *
 * <p>路由表是 Gateway 本地判定与 access-service 在线判定的共同底座，这里锁定三件事：路径模式只接受
 * 精确路径与尾部 {@code /**} 两种形态；匹配取全部命中且不吞掉歧义；通配与精确的匹配边界不因
 * 百分号转义而漂移。</p>
 */
class AdmissionRouteTableTest {

    private static final AdmissionRequirement VIEW = new AdmissionRequirement("REPORT", "VIEW");
    private static final AdmissionRequirement EXPORT = new AdmissionRequirement("REPORT", "EXPORT");
    private static final AdmissionRequirement USER_MANAGE = new AdmissionRequirement("USER", "MANAGE");

    static RouteEntry route(String method, String pattern, AdmissionRequirement requirement) {
        return new RouteEntry(method, pattern, requirement);
    }

    static Stream<String> supportedPatterns() {
        return Stream.of(
            "/api/example/demo/hello",
            "/",
            "/api/example/report/**",
            "/api/**",
            "/**",
            // 大小写与非保留字符原样保留，属于规范化形态
            "/API/Example/a-b_c.d~e/**",
            // 大写十六进制转义是规范化形态（%2F 不升格为分隔符）
            "/api/foo%2Fbar",
            "/api/foo%2Fbar/**");
    }

    static Stream<String> unsupportedPatterns() {
        return Stream.of(
            // 段内通配与路径变量
            "/api/example/report/*",
            "/api/example/report/*/view",
            "/api/{module}/sync",
            "/api/example/{id:[0-9]+}/view",
            "/api/per?/sync",
            "/api/example/{*rest}",
            // 中间的 **
            "/api/**/sync",
            "/api/example/**/view",
            // 未规范化的字面量
            "/api/example//report",
            "/api/example/report/",
            // 根前缀的重复斜杠：剥掉尾部 /** 后只剩「/」，但整个写法不是规范化形态（重复斜杠），
            // 预编译后只命中根路径，是一条静默的死路由
            "//**",
            "/api/example/report;x=1",
            "/api/example/report/**;x=1",
            "/api/foo;x/**",
            "/api/fo o/report",
            "/api/foo%2fbar",
            "/api/%63aptcha",
            // 非法路径
            "api/example/report",
            "/api/example/../report",
            "/api/example/%2E%2E/report",
            "");
    }

    @ParameterizedTest(name = "支持：{0}")
    @MethodSource("supportedPatterns")
    void shouldSupport_whenExactPathOrTrailingDoubleWildcard(String pattern) {
        assertThat(AdmissionRouteTable.supports(pattern)).isTrue();
        // 受支持的模式都能编译
        AdmissionRouteTable.of(List.of(route("POST", pattern, VIEW)));
    }

    @ParameterizedTest(name = "拒绝：{0}")
    @MethodSource("unsupportedPatterns")
    void shouldRejectPattern_whenNotExactPathOrTrailingDoubleWildcard(String pattern) {
        assertThat(AdmissionRouteTable.supports(pattern)).isFalse();
    }

    @Test
    void shouldRejectNullPattern() {
        assertThat(AdmissionRouteTable.supports(null)).isFalse();
    }

    @Test
    void shouldThrowWithName_whenCompilingUnsupportedPattern() {
        assertThatThrownBy(() -> AdmissionRouteTable.of(List.of(route("POST", "/api/**/sync", VIEW))))
            .isInstanceOf(AdmissionRoutePatternException.class)
            .hasMessageContaining("/api/**/sync");
    }

    @Test
    void shouldThrow_whenRouteMethodOrRequirementMissing() {
        assertThatThrownBy(() -> AdmissionRouteTable.of(List.of(route(null, "/a", VIEW))))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> AdmissionRouteTable.of(List.of(route("POST", "/a", null))))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldReturnExactRequirement_whenPathEqualsRoute() {
        AdmissionRouteTable<AdmissionRequirement> table = AdmissionRouteTable.of(List.of(
            route("POST", "/api/example/demo/hello", VIEW),
            route("POST", "/api/example/demo/other", EXPORT)));

        assertThat(table.match("POST", "/api/example/demo/hello")).containsExactly(VIEW);
        assertThat(table.match("POST", "/api/example/demo/missing")).isEmpty();
    }

    @Test
    void shouldMatchIgnoringMethodCase() {
        AdmissionRouteTable table = AdmissionRouteTable.of(List.of(route("get", "/api/a", VIEW)));

        assertThat(table.match("GET", "/api/a")).containsExactly(VIEW);
        assertThat(table.match("get", "/api/a")).containsExactly(VIEW);
        assertThat(table.match("POST", "/api/a")).isEmpty();
    }

    @Test
    void shouldMatchBasePathAndDescendantsButNotSiblingPrefix_whenTrailingDoubleWildcard() {
        AdmissionRouteTable table = AdmissionRouteTable.of(List.of(route("POST", "/api/example/report/**", VIEW)));

        assertThat(table.match("POST", "/api/example/report")).containsExactly(VIEW);
        assertThat(table.match("POST", "/api/example/report/list")).containsExactly(VIEW);
        assertThat(table.match("POST", "/api/example/report/a/b")).containsExactly(VIEW);
        // 前缀相同的相邻命名空间不是子路径
        assertThat(table.match("POST", "/api/example/reportx")).isEmpty();
        assertThat(table.match("POST", "/api/example")).isEmpty();
    }

    @Test
    void shouldDeduplicate_whenExactAndWildcardCarrySameRequirement() {
        AdmissionRouteTable<AdmissionRequirement> table = AdmissionRouteTable.of(List.of(
            route("POST", "/api/example/report/list", VIEW),
            route("POST", "/api/example/report/**", VIEW)));

        assertThat(table.match("POST", "/api/example/report/list")).containsExactly(VIEW);
    }

    @Test
    void shouldKeepBothRequirements_whenExactAndWildcardDiffer() {
        // 精确路由要求更强：两条命中都要交回调用方，由它按配置故障阻断，不能只剩较弱的那条
        AdmissionRouteTable<AdmissionRequirement> table = AdmissionRouteTable.of(List.of(
            route("POST", "/api/example/report/**", VIEW),
            route("POST", "/api/example/report/export", EXPORT)));

        assertThat(table.match("POST", "/api/example/report/export"))
            .containsExactlyInAnyOrder(VIEW, EXPORT);
        assertThat(table.match("POST", "/api/example/report/list")).containsExactly(VIEW);
    }

    @Test
    void shouldKeepBothRequirements_whenSameMethodAndPathRegisteredTwice() {
        // 唯一索引含资源实体：同一方法同一路径可被两条 API 登记各自占用，要求未必相同
        AdmissionRouteTable<AdmissionRequirement> table = AdmissionRouteTable.of(List.of(
            route("POST", "/api/a", VIEW),
            route("POST", "/api/a", USER_MANAGE)));

        assertThat(table.match("POST", "/api/a")).containsExactlyInAnyOrder(VIEW, USER_MANAGE);
        assertThat(table.size()).isEqualTo(2);
    }

    @Test
    void shouldNotPromoteEncodedSeparatorToPathStructure() {
        AdmissionRouteTable<AdmissionRequirement> table = AdmissionRouteTable.of(List.of(
            route("POST", "/api/foo/bar", VIEW),
            route("POST", "/api/foo/**", EXPORT)));

        // %2F 是段内数据：既不命中跨段精确路由，也不命中把它当作子路径的通配路由
        assertThat(table.match("POST", "/api/foo%2Fbar")).isEmpty();
        assertThat(table.match("POST", "/api/foo%2Fbar/child")).isEmpty();
    }

    @Test
    void shouldMatchNothing_whenTableIsEmptyOrArgumentsMissing() {
        AdmissionRouteTable<AdmissionRequirement> table = AdmissionRouteTable.of(List.of());

        assertThat(table.size()).isZero();
        assertThat(table.match("POST", "/api/a")).isEmpty();
        assertThat(table.match(null, "/api/a")).isEmpty();
        assertThat(table.match("POST", null)).isEmpty();
    }

    @Test
    void shouldReturnMatchedPatterns_whenTableSelectsRoutesByPattern() {
        // 在线判定先选命中路由再解析其要求（目录检查限于当前要求）：值取路径模式自身
        AdmissionRouteTable<String> selector = AdmissionRouteTable.compile(List.of(
            new AdmissionRouteTable.Route<>("POST", "/api/example/report/**", "/api/example/report/**"),
            new AdmissionRouteTable.Route<>("POST", "/api/example/report/export", "/api/example/report/export"),
            new AdmissionRouteTable.Route<>("GET", "/api/example/report/**", "/api/example/report/**")));

        assertThat(selector.match("post", "/api/example/report/export"))
            .containsExactlyInAnyOrder("/api/example/report/**", "/api/example/report/export");
        assertThat(selector.match("POST", "/api/example/report/list"))
            .containsExactly("/api/example/report/**");
        assertThat(selector.match("DELETE", "/api/example/report/list")).isEmpty();
    }

    @Test
    void shouldThrow_whenGenericRouteValueMissing() {
        assertThatThrownBy(() -> AdmissionRouteTable.compile(List.of(
            new AdmissionRouteTable.Route<>("POST", "/api/a", null))))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldExposeSingleSnapshotSchemaVersion() {
        // 两层快照消息带同一个协议版本号：路由表与候选必须一起升级，不能各提各的
        assertThat(cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION)
            .isEqualTo(cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION)
            .isEqualTo(AdmissionSnapshotSchema.CURRENT_SCHEMA_VERSION);
    }

    @ParameterizedTest(name = "旧版合并快照版本 {0} 不再识别")
    @ValueSource(ints = {0, 1, 2, 3, 5})
    void shouldNotRecognizeVersionsOtherThanCurrent(int schemaVersion) {
        assertThat(AdmissionSnapshotSchema.isKnown(schemaVersion)).isFalse();
        assertThat(cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp
            .isKnownSchemaVersion(schemaVersion)).isFalse();
        assertThat(cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp
            .isKnownSchemaVersion(schemaVersion)).isFalse();
    }

    @Test
    void shouldRecognizeCurrentVersion() {
        assertThat(AdmissionSnapshotSchema.isKnown(AdmissionSnapshotSchema.CURRENT_SCHEMA_VERSION)).isTrue();
    }
}
