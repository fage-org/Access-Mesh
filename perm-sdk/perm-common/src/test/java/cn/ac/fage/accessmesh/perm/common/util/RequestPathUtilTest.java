package cn.ac.fage.accessmesh.perm.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 请求路径规范化规则锁（T-ACCESS-180）。
 *
 * <p>Gateway 与全部下游服务共用本函数计算签名域里的 {@code normalizedPath}，并供 Gateway 的
 * 白名单／透传／路由匹配消费。这里逐条锁定：剥离查询串与片段、剥离矩阵参数、折叠重复斜杠、
 * 丢弃当前目录段与尾斜杠、拒绝 {@code ..} 穿越段、只解码非保留字符并把十六进制大写归一。
 * 每条规则都同时是「两侧一致」的前提：改任何一条都必须重新核实转发链路的实测行为。</p>
 */
class RequestPathUtilTest {

    static Stream<Arguments> normalizations() {
        return Stream.of(
            // 空值与根
            Arguments.of(null, "/"),
            Arguments.of("", "/"),
            Arguments.of("/", "/"),
            Arguments.of("/?a=1", "/"),
            // 只有查询串或片段：路径部分为空，同样是根路径（不得抛出下标越界）
            Arguments.of("?a=1", "/"),
            Arguments.of("#frag", "/"),
            Arguments.of("?", "/"),
            Arguments.of("#", "/"),
            // 原样
            Arguments.of("/api/access/user/list", "/api/access/user/list"),
            // 剥离查询串与片段
            Arguments.of("/api/access/user/list?a=1&b=2", "/api/access/user/list"),
            Arguments.of("/api/access/user/list#frag", "/api/access/user/list"),
            Arguments.of("/api/access/user/list;a=1?b=2#c", "/api/access/user/list"),
            // 剥离路径段矩阵参数（逐段，含查询串形态与首段）
            Arguments.of("/api/access/user/list;a=1", "/api/access/user/list"),
            Arguments.of("/api/access/user;a=1/list;b=2;c=3", "/api/access/user/list"),
            Arguments.of("/api/access/user/list;jsessionid=abc", "/api/access/user/list"),
            Arguments.of("/;a=1/api;x=1/access/", "/api/access"),
            Arguments.of("/api/access;/user/list", "/api/access/user/list"),
            // 折叠重复斜杠（含首尾）
            Arguments.of("/api/access//user///list", "/api/access/user/list"),
            Arguments.of("//api/access/user/list", "/api/access/user/list"),
            Arguments.of("///", "/"),
            // 丢弃当前目录段
            Arguments.of("/api/access/user/./list", "/api/access/user/list"),
            Arguments.of("/api/access/./user/.", "/api/access/user"),
            Arguments.of("/./api/access", "/api/access"),
            Arguments.of("/api/access/.;x=1/user", "/api/access/user"),
            // 统一尾斜杠
            Arguments.of("/api/access/user/list/", "/api/access/user/list"),
            // 只解码非保留字符（RFC 3986 unreserved）
            Arguments.of("/api/access/user/%7Elist", "/api/access/user/~list"),
            Arguments.of("/api/access/user/li%73t", "/api/access/user/list"),
            Arguments.of("/api/access/user/%6cist", "/api/access/user/list"),
            Arguments.of("/api/access/user/%2D%2E%5F%31", "/api/access/user/-._1"),
            // 保留字符的转义保持编码，十六进制统一大写（%2F 不升格为分隔符，%3B 不升格为矩阵参数）
            Arguments.of("/api/access/user/list%2Fdetail", "/api/access/user/list%2Fdetail"),
            Arguments.of("/api/access/user/list%2fdetail", "/api/access/user/list%2Fdetail"),
            Arguments.of("/api/access/user/list%3Ba=1", "/api/access/user/list%3Ba%3D1"),
            Arguments.of("/api/access/user/list%3ba=1", "/api/access/user/list%3Ba%3D1"),
            Arguments.of("/api/access/user/list%25", "/api/access/user/list%25"),
            Arguments.of("/api/access/user/list%3f", "/api/access/user/list%3F"),
            Arguments.of("/api/access/a%20b", "/api/access/a%20b"),
            Arguments.of("/api/access/%E7%94%A8%E6%88%B7/list", "/api/access/%E7%94%A8%E6%88%B7/list"),
            Arguments.of("/api/access/%e7%94%a8", "/api/access/%E7%94%A8"),
            Arguments.of("/api/access/%00", "/api/access/%00"),
            // 未转义的非保留字符一律转义：规范化结果是纯 ASCII，且不出现 / 以外的结构性字符
            Arguments.of("/api/access/a|b", "/api/access/a%7Cb"),
            Arguments.of("/api/access/a:b@c,d=e+f", "/api/access/a%3Ab%40c%2Cd%3De%2Bf"),
            Arguments.of("/api/access/li~st.-_09AZ", "/api/access/li~st.-_09AZ"),
            // 不是整段 .. 的点号是普通段名
            Arguments.of("/api/access/...", "/api/access/..."),
            Arguments.of("/api/access/..a", "/api/access/..a"),
            Arguments.of("/api/access/a..", "/api/access/a.."),
            Arguments.of("/api/access/.hidden", "/api/access/.hidden"),
            Arguments.of("/api/access/%2E%2Elist", "/api/access/..list"),
            // 大小写敏感
            Arguments.of("/api/access/User/List", "/api/access/User/List")
        );
    }

    static Stream<String> traversalPaths() {
        return Stream.of(
            "/api/access/auth/../user/list",
            "/api/..",
            "/..",
            "/../",
            "/a/..",
            "/a/../",
            "/a/../../b",
            "/api/access/auth/./../user/list",
            // 矩阵参数先剥离再判穿越：/..;/ 类写法不得借参数遮蔽穿越段
            "/api/access/..;/user/list",
            "/api/access/auth/..;jsessionid=x/user/list",
            // 编码变体：点号是非保留字符，解码后成段即穿越
            "/api/access/auth/%2E%2E/user/list",
            "/api/access/auth/%2e%2e/user/list",
            "/api/access/auth/.%2E/user/list",
            "/api/access/auth/%2e./user/list",
            "/api/access/auth/%2E.;x=1/user/list",
            "/api/access/%2E%2E"
        );
    }

    static Stream<String> malformedPaths() {
        return Stream.of(
            // 相对路径
            "api/access/user/list",
            "*",
            " ",
            // 畸形百分号转义
            "/api/access/user%",
            "/api/access/user%zz",
            "/api/access/user%2",
            "/api/access/user%A",
            "/api/access/%G1",
            // 全角数字不是十六进制位
            "/api/access/%\uFF11\uFF12",
            // 非法 UTF-8 字节序列
            "/api/access/%C3%28",
            "/api/access/%E7%94",
            "/api/access/%ED%A0%80",
            "/api/access/%C0%80",
            "/api/access/%F4%90%80%80",
            "/api/access/%FF"
        );
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("normalizations")
    void shouldNormalize_whenPathMatchesRule(String rawPath, String expected) {
        assertThat(RequestPathUtil.normalizedPath(rawPath)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("normalizations")
    void shouldBeIdempotent_whenAppliedToNormalizedResult(String rawPath, String expected) {
        assertThat(RequestPathUtil.normalizedPath(expected)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("traversalPaths")
    void shouldReject_whenSegmentIsDotDot(String rawPath) {
        assertThatThrownBy(() -> RequestPathUtil.normalizedPath(rawPath))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("malformedPaths")
    void shouldReject_whenPathIsMalformed(String rawPath) {
        assertThatThrownBy(() -> RequestPathUtil.normalizedPath(rawPath))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("同一资源的不同写法归一到同一规范化路径（两侧各自对原始路径求值后可相等）")
    void shouldCollapseVariantSpellings_whenTheyAddressTheSameResource() {
        List<String> variants = List.of(
            "/api/access/user/list",
            "/api/access/user/list/",
            "/api/access//user//list",
            "/api/access/user/./list",
            "/api/access/user/list;x=1",
            "/api/access/user;a=1/list;b=2",
            "/api/access/user/li%73t?x=1");

        String canonical = RequestPathUtil.normalizedPath("/api/access/user/list");
        assertThat(variants)
            .allSatisfy(raw -> assertThat(RequestPathUtil.normalizedPath(raw)).isEqualTo(canonical));
    }

    @Test
    @DisplayName("规范化结果只含非保留字符、斜杠与百分号转义")
    void shouldProduceAsciiWithoutStructuralEscapes_whenNormalized() {
        List<String> samples = List.of(
            "/api/access/a|b;c", "/api/access/a:b", "/api/access/%2F%3B", "/api/access/中 文");

        for (String raw : samples) {
            String normalized = RequestPathUtil.normalizedPath(raw);
            assertThat(normalized.chars().allMatch(c -> c < 0x80)).as(raw).isTrue();
            // 去掉全部 %XX 转义后只剩非保留字符与斜杠
            String unescaped = normalized.replaceAll("%[0-9A-F]{2}", "");
            assertThat(unescaped).as(raw).matches("[A-Za-z0-9._~/-]*");
        }
    }

    @Test
    @DisplayName("拒绝原因不回显原始路径（防日志注入）")
    void shouldNotEchoRawPath_whenRejecting() {
        assertThatThrownBy(() -> RequestPathUtil.normalizedPath("/api/access/auth/../user"))
            .hasMessageNotContaining("auth");
    }
}
