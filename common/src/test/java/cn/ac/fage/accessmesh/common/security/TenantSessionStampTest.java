package cn.ac.fage.accessmesh.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TenantSessionStampTest {

    @Test
    void shouldAdmitOnlyWhenEpochAndCredentialVersionBothMatch() {
        var stamp = TenantSessionStamp.from(7L, 6L, false);
        var gate = TenantGateState.fromWire("ENABLED|7|3");
        assertThat(stamp.admits(gate, 6L)).isTrue();
        // 令牌签发后改过密：凭据代次落后即失效，即使租户代次未变
        assertThat(stamp.admits(gate, 7L)).isFalse();
        assertThat(stamp.admits(TenantGateState.fromWire("ENABLED|8|4"), 6L)).isFalse();
        assertThat(stamp.admits(TenantGateState.fromWire("DISABLED|7|3"), 6L)).isFalse();
        assertThat(stamp.admits(TenantGateState.fromWire("BLOCKED|7|3"), 6L)).isFalse();
    }

    @Test
    void shouldRejectStampsMissingAnyComponent() {
        // 升级前签发或被篡改的令牌缺任一标记：拒绝，不猜测代次
        assertThat(TenantSessionStamp.from(null, 6L, false)).isNull();
        assertThat(TenantSessionStamp.from(7L, null, false)).isNull();
        assertThat(TenantSessionStamp.from(7L, 0, false)).isNull();
        assertThat(TenantSessionStamp.from(-1L, 6L, false)).isNull();
        assertThat(TenantSessionStamp.from("bad", 6L, false)).isNull();
        assertThat(TenantSessionStamp.from(7L, "bad", false)).isNull();
        assertThat(TenantSessionStamp.from(7L, 6L, null)).isNull();
        assertThat(TenantSessionStamp.from(7L, 6L, "true")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENABLED|7|3", "DISABLED|7|3", "BLOCKED|7|3", "ENABLED|8|3"})
    void shouldAdmitOnlyEnabledGateWithMatchingEpoch(String wire) {
        // 账号会话里的代次经 JSON 往返可能是 Integer：按十进制文本解析
        assertThat(TenantSessionStamp.from(7, 6, true).admits(TenantGateState.fromWire(wire), 6))
            .isEqualTo("ENABLED|7|3".equals(wire));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"0", "-3", "abc", " "})
    void shouldReadMissingCurrentCredentialVersionAsZero(String value) {
        assertThat(TenantSessionStamp.currentCredentialVersion(value)).isZero();
    }

    @Test
    void shouldReadCurrentCredentialVersionAcrossNumberTypes() {
        assertThat(TenantSessionStamp.currentCredentialVersion(6)).isEqualTo(6L);
        assertThat(TenantSessionStamp.currentCredentialVersion(6L)).isEqualTo(6L);
        assertThat(TenantSessionStamp.currentCredentialVersion("6")).isEqualTo(6L);
    }
}
