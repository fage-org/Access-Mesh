package cn.ac.fage.accessmesh.perm.common.cel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 纯字节级 CIDR 匹配回归锁（T-ACCESS-175 自 {@code ConditionEvalUtils} 平移，T-PERM-109 语义不变）：
 * 非法前缀、非法地址字面量与结构非法形态一律按异常拒绝，数值解析仅接受字面量形态
 * （无 InetAddress / DNS 副作用）。判定器消费方（{@code cidrMatch}）把异常按求值失败处理，
 * 白名单 {@code cidrMatch(...)} 与黑名单 {@code !cidrMatch(...)} 同为 fail-closed。
 */
class CidrMatchTest {

    private static boolean whitelistSatisfied(String cidrText) {
        return CidrMatch.matches("10.1.2.3", List.of(cidrText));
    }

    private static boolean blacklistSatisfied(String cidrText) {
        return !CidrMatch.matches("10.1.2.3", List.of(cidrText));
    }

    @Test
    @DisplayName("白名单 /-1 与 /-100：非法负前缀不满足")
    void whitelistNegativePrefixNotSatisfied() {
        assertThatThrownBy(() -> whitelistSatisfied("192.168.0.0/-1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> whitelistSatisfied("10.0.0.0/-100")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("黑名单 IPv4 /33：超地址族位数不满足（异常穿过取反，不得经「无匹配→反转」放行）")
    void blacklistOverFamilyBitsNotSatisfied() {
        assertThatThrownBy(() -> blacklistSatisfied("192.168.0.0/33")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("合法 /0 与 /32 用途保持：/0 匹配同族全部、/32 精确单址、/24 前缀匹配")
    void legitPrefixesPreserved() {
        assertThat(whitelistSatisfied("0.0.0.0/0")).isTrue();
        assertThat(whitelistSatisfied("10.1.2.3/32")).isTrue();
        assertThat(whitelistSatisfied("10.1.2.0/24")).isTrue();
        assertThat(whitelistSatisfied("10.1.2.4/32")).isFalse();
        // 黑名单合法无匹配 → 允许（既有语义保持）
        assertThat(blacklistSatisfied("192.168.0.0/16")).isTrue();
    }

    @Test
    @DisplayName("列表含任一非法项 → 整条 IP 条件不满足（白/黑名单同 fail-closed）")
    void anyInvalidEntryFailsWholeCondition() {
        assertThatThrownBy(() -> CidrMatch.matches("10.1.2.3", List.of("10.0.0.0/8", "192.168.0.0/-1")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CidrMatch.matches("10.1.2.3", List.of("172.16.0.0/12", "192.168.0.0/33")))
            .isInstanceOf(IllegalArgumentException.class);
        // 合法项在前、非法项在后：先校验后匹配，合法项命中不得短路遮蔽非法项
        assertThatThrownBy(() -> CidrMatch.matches("10.1.2.3", List.of("10.0.0.0/8", ":::/64")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("主机名样串/带符号前缀/非数字前缀：形态拒绝（无 DNS 解析路径）")
    void hostnameAndMalformedPrefixesRejected() {
        for (String bad : new String[] {
            "evil.example.com", "evil.example.com/24", "10.0.0.0/+8", "10.0.0.0/ 8",
            "10.0.0.0/8x", "10.0.0.0/", "10.0.0.256/24", "999.1.1.1",
            "10.0.0.0/1234", "not-an-ip"}) {
            assertThat(CidrMatch.isValid(bad)).as("isValid(%s)", bad).isFalse();
        }
        // 客户端值同样须为字面量：主机名样串不做 DNS 解析、按畸形拒绝
        assertThatThrownBy(() -> CidrMatch.matches("evil.example.com", List.of("10.0.0.0/8")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("合法形态：单地址、/0、IPv6 字面量与 /128；IPv4 /33、IPv6 /129、负前缀拒绝")
    void validFormsAccepted() {
        assertThat(CidrMatch.isValid("10.1.2.3")).isTrue();
        assertThat(CidrMatch.isValid("0.0.0.0/0")).isTrue();
        assertThat(CidrMatch.isValid("10.0.0.0/8")).isTrue();
        assertThat(CidrMatch.isValid("192.168.1.0/32")).isTrue();
        assertThat(CidrMatch.isValid("2001:db8::/32")).isTrue();
        assertThat(CidrMatch.isValid("::1/128")).isTrue();
        assertThat(CidrMatch.isValid("192.168.1.0/33")).isFalse();
        assertThat(CidrMatch.isValid("2001:db8::/129")).isFalse();
        assertThat(CidrMatch.isValid("::1/-1")).isFalse();
    }

    @Test
    @DisplayName("IPv6 匹配与跨族不匹配保持：同族前缀匹配、IPv4 条目不匹配 IPv6 客户端")
    void ipv6MatchingPreserved() {
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::1", "2001:db8::/32")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::1", "2001:db9::/32")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::1", "10.0.0.0/8")).isFalse();
    }

    @Test
    @DisplayName("结构非法但字符集合法的 IPv6（:::）→ 拒绝（黑白名单均不满足）")
    void structurallyInvalidIpv6NotSatisfied() {
        assertThat(CidrMatch.isValid(":::/64")).isFalse();
        assertThatThrownBy(() -> CidrMatch.matches("2001:db8::1", List.of("172.16.0.0/12", ":::/64")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CidrMatch.matches("10.1.2.3", List.of("10.0.0.0/8", ":::/64")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("全角/Unicode 数字形态拒绝（解析链路仅认 ASCII）")
    void unicodeDigitsRejected() {
        assertThat(CidrMatch.isValid("１.２.３.４/24")).isFalse();
        assertThat(CidrMatch.isValid("10.0.0.0/２４")).isFalse();
    }

    @Test
    @DisplayName("合法 IPv6 结构形态保持：全零/压缩/全 8 组/IPv4 映射尾；超界结构与 zone 拒绝")
    void legitIpv6StructuresPreserved() {
        assertThat(CidrMatch.isValid("::")).isTrue();
        assertThat(CidrMatch.isValid("::1")).isTrue();
        assertThat(CidrMatch.isValid("2001:db8:0:0:0:0:0:1/128")).isTrue();
        assertThat(CidrMatch.isValid("fe80::1/10")).isTrue();
        assertThat(CidrMatch.isValid("::ffff:192.168.1.1/96")).isTrue();
        assertThat(CidrMatch.isValid("1:2:3:4:5:6:7:8")).isTrue();
        assertThat(CidrMatch.isValid("1:2:3:4:5:6:7:8:9")).isFalse();
        assertThat(CidrMatch.isValid("12345::/16")).isFalse();
        for (String zoned : List.of("fe80::1%eth0/10", "fe80::1%1/10", "fe80::1%/10", "::ffff:192.168.1.0%1/120")) {
            assertThat(CidrMatch.isValid(zoned)).as("isValid(%s)", zoned).isFalse();
        }
    }

    @Test
    @DisplayName("IPv4 点分尾不在整地址末位（1.2.3.4::）→ 拒绝")
    void ipv4TailNotAtAddressEndRejected() {
        assertThat(CidrMatch.isValid("1.2.3.4::/64")).isFalse();
        assertThat(CidrMatch.isValid("1.2.3.4::5:6/64")).isFalse();
        assertThat(CidrMatch.isValid("::1.2.3.4")).isTrue();
        assertThat(CidrMatch.isValid("1:2:3:4:5:6:1.2.3.4/96")).isTrue();
        assertThatThrownBy(() -> CidrMatch.matches("2001:db8::1", List.of("1.2.3.4::/64")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("数值化匹配正确性——v4 映射尾按字节前缀比较、跨族不匹配、边界前缀")
    void numericByteMatchingPreserved() {
        assertThat(CidrMatch.ipMatchesCidr("::ffff:192.168.1.5", "::ffff:192.168.1.0/120")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("::ffff:192.168.1.5", "::ffff:192.168.2.0/120")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::1", "2001:db8::/64")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8:8000::1", "2001:db8::/64")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::1", "2001:db8::/127")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::2", "2001:db8::/127")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("10.1.2.3", "10.1.2.0/24")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("10.1.2.3", "::/0")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("::1", "0.0.0.0/0")).isFalse();
    }

    @Test
    @DisplayName("压缩右侧非法（超界组/非 hex 组/非法 v4 尾）→ 拒绝而非 NPE")
    void compressionRightSideInvalidRejectedNotNpe() {
        for (String bad : List.of("2001:db8::12345/64", "::gggg/64", "2001:db8::1.2.3.4.5/64",
            "::1.2.3.4.5", "::ffff:1.2.3.4.5/64")) {
            assertThat(CidrMatch.isValid(bad)).as("isValid(%s)", bad).isFalse();
        }
        assertThatThrownBy(() -> CidrMatch.matches("10.1.2.3", List.of("172.16.0.0/12", "::ffff:1.2.3.4.5/64")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("mapped↔v4 跨族归一：mapped 客户端命中普通 v4 网段，mapped 网段经前缀换算命中 v4 客户端")
    void mappedV4CrossFamilyMatching() {
        assertThat(CidrMatch.ipMatchesCidr("::ffff:10.1.2.3", "10.0.0.0/8")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("::ffff:192.168.1.5", "10.0.0.0/8")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("10.1.2.3", "::ffff:10.0.0.0/104")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("192.168.1.5", "::ffff:10.0.0.0/104")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::1", "10.0.0.0/8")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("10.1.2.3", "::/0")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("::1", "0.0.0.0/0")).isFalse();
        assertThat(CidrMatch.matches("::ffff:10.1.2.3", List.of("10.0.0.0/8"))).isTrue();
        assertThat(CidrMatch.matches("::ffff:192.168.1.5", List.of("10.0.0.0/8"))).isFalse();
    }

    @Test
    @DisplayName("无前缀单地址按字节等值——mapped↔v4 等价、IPv6 压缩↔全写等价")
    void singleAddressByteEquality() {
        assertThat(CidrMatch.ipMatchesCidr("::ffff:10.1.2.3", "10.1.2.3")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("2001:0db8:0000:0000:0000:0000:0000:0001", "2001:db8::1")).isTrue();
        assertThat(CidrMatch.ipMatchesCidr("::ffff:10.1.2.4", "10.1.2.3")).isFalse();
        assertThat(CidrMatch.ipMatchesCidr("2001:db8::2", "2001:db8::1")).isFalse();
    }

    @Test
    @DisplayName("畸形客户端 IP 一律拒绝（空串、空白、端口形态、方括号形态、null）")
    void malformedClientIpRejected() {
        for (String bad : Arrays.asList(null, "", " 10.1.2.3", "10.1.2.3:8080", "[::1]", "10.1.2.3/32", "10.1.2.3 ")) {
            assertThatThrownBy(() -> CidrMatch.matches(bad, List.of("0.0.0.0/0")))
                .as("matches(%s)", bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("空列表不匹配任何地址（无条目可命中，不属于畸形输入）")
    void emptyListNeverMatches() {
        assertThat(CidrMatch.matches("10.1.2.3", List.of())).isFalse();
    }
}
