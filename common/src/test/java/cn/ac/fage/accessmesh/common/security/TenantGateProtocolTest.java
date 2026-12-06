package cn.ac.fage.accessmesh.common.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 协议静态锁：行为证据（条件写入、过期、禁用 INFO 的 Redis 可执行）见 access-service 的 TenantGateRedisIT。 */
class TenantGateProtocolTest {

    @Test
    void scriptShouldStaySingleKeyWithoutInfoOrBatchCommands() {
        String script = TenantGateProtocol.scriptText();
        // 脚本只允许调用 GET/SET：INFO/run_id 绑定单主进程的防线已由 gate_revision 条件写入取代，
        // 多键命令（MGET/READ_BATCH）在 Redis Cluster 跨槽失败
        var commands = java.util.regex.Pattern.compile("redis\\.(?:p?call)\\('([A-Z]+)'").matcher(script);
        var used = new java.util.TreeSet<String>();
        while (commands.find()) used.add(commands.group(1));
        assertThat(used).containsExactlyInAnyOrder("GET", "SET");
        assertThat(script).doesNotContain("run_id").doesNotContain("KEYS[2]").doesNotContain("READ_BATCH");
        assertThat(script).contains("KEYS[1]").contains("'PX'");
    }

    @Test
    void shouldKeyEachTenantSeparatelyOutsideExternalNamespace() {
        assertThat(TenantGateProtocol.key(7)).isEqualTo("access:tenant-gate:7");
        assertThatThrownBy(() -> TenantGateProtocol.key(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TenantGateProtocol.key(-1)).isInstanceOf(IllegalArgumentException.class);
        // 回源端点不在 /api/access 外部命名空间内，Gateway 路由谓词不覆盖
        assertThat(TenantGateProtocol.RESOLVE_PATH).isEqualTo("/internal/tenant-gate/resolve");
    }

    @Test
    void resolveResponseShouldDecodeToGateState() {
        var state = new TenantGateResolveResp(7, "DISABLED", 8, 4).state();
        assertThat(state.status()).isEqualTo(TenantGateState.Status.DISABLED);
        assertThat(state.permitsService()).isFalse();
        assertThat(new TenantGateResolveResp(7, "ENABLED", 8, 5).state().permitsSession(8)).isTrue();
        assertThat(new TenantGateResolveResp(7, "UNKNOWN", 8, 5).state().needsResolve()).isTrue();
    }
}
