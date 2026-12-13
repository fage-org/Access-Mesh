package cn.ac.fage.accessmesh.perm.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link GatewayIdentityCredential#clientIp}：下游从转发 IP 头取参与签名的客户端 IP。 */
class GatewayIdentityCredentialTest {

    @ParameterizedTest(name = "「{0}」")
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    @DisplayName("转发 IP 头缺失或空白：客户端 IP 取空串占位（与签发侧对端地址不可得时同形）")
    void shouldUseEmptyPlaceholder_whenForwardedForHeaderIsMissingOrBlank(String header) {
        assertThat(GatewayIdentityCredential.clientIp(header)).isEqualTo("");
    }

    @Test
    @DisplayName("Gateway 重建的单值转发 IP 头：去首尾空白")
    void shouldTrim_whenForwardedForHeaderHasSingleValue() {
        assertThat(GatewayIdentityCredential.clientIp(" 203.0.113.9 ")).isEqualTo("203.0.113.9");
    }

    @Test
    @DisplayName("多值转发 IP 头：取首段（其余是途经代理）")
    void shouldTakeFirstSegment_whenForwardedForHeaderHasMultipleValues() {
        assertThat(GatewayIdentityCredential.clientIp("203.0.113.9, 10.0.0.1")).isEqualTo("203.0.113.9");
    }
}
