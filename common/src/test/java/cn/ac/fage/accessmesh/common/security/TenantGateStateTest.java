package cn.ac.fage.accessmesh.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantGateStateTest {

    @Test
    void shouldSeparateSessionGenerationFromServiceAvailability() {
        TenantGateState active = TenantGateState.fromWire("ENABLED|7|3");
        assertThat(active.permitsService()).isTrue();
        assertThat(active.permitsSession(7)).isTrue();
        assertThat(active.permitsSession(6)).isFalse();
        assertThat(active.permitsSession(8)).isFalse();
        assertThat(active.needsResolve()).isFalse();

        TenantGateState disabled = TenantGateState.fromWire("DISABLED|8|4");
        assertThat(disabled.status()).isEqualTo(TenantGateState.Status.DISABLED);
        assertThat(disabled.permitsService()).isFalse();
        assertThat(disabled.permitsSession(8)).isFalse();
        assertThat(disabled.needsResolve()).isFalse();
    }

    @Test
    void shouldTreatPreBlockRecordAsResolvedFromDatabase() {
        // 预阻断记录不是可放行状态，也不是终态：读路径必须回源数据库事实
        TenantGateState blocked = TenantGateState.fromWire("BLOCKED|7|3");
        assertThat(blocked.status()).isEqualTo(TenantGateState.Status.BLOCKED);
        assertThat(blocked.needsResolve()).isTrue();
        assertThat(blocked.permitsService()).isFalse();
        assertThat(TenantGateState.unavailable().needsResolve()).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ENABLED", "ENABLED|7", "ENABLED|7|0", "ENABLED|7|-1", "ENABLED|0|1",
        "ENABLED|bad|1", "ENABLED|7|bad", "ENABLED|9223372036854775808|1", "ENABLED|7|9223372036854775808",
        "ENABLED|1|1|extra", "enabled|1|1", "UNKNOWN|1|1", "UNAVAILABLE|0|0", "DISABLED|0|1", "ENABLED|01|1",
        "ENABLED|1|01"})
    void shouldDenyMalformedOrUnknownState(String wire) {
        TenantGateState state = TenantGateState.fromWire(wire);
        assertThat(state.status()).isEqualTo(TenantGateState.Status.UNAVAILABLE);
        assertThat(state.permitsService()).isFalse();
        assertThat(state.permitsSession(1)).isFalse();
    }

    @Test
    void shouldPreserveExactGenerationBeyondLuaIntegerPrecision() {
        TenantGateState state = TenantGateState.fromWire("ENABLED|9007199254740993|9007199254740995");
        assertThat(state.permitsSession(9007199254740993L)).isTrue();
        assertThat(state.permitsSession(9007199254740992L)).isFalse();
        assertThat(state.gateRevision()).isEqualTo(9007199254740995L);
    }

    @Test
    void shouldRejectInconsistentConstructorInput() {
        assertThatThrownBy(() -> new TenantGateState(TenantGateState.Status.ENABLED, 0, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TenantGateState(TenantGateState.Status.BLOCKED, 1, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TenantGateState(TenantGateState.Status.UNAVAILABLE, 1, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
