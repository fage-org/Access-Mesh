package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateProtocol;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantGateState.Status;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 租户门禁单键协议对真实 Redis 的行为（T-ACCESS-167）：预阻断、按 gate_revision 严格大于的条件发布、
 * 持行锁修复、带过期时间、格式非法记录的读取结论，以及在禁用 INFO 且只放行门禁键的 ACL 账号下可运行。
 */
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
class TenantGateRedisIT {
    private static final long TENANT_A = 70101L;
    private static final long TENANT_B = 70102L;
    private static final long TENANT_WITHOUT_RECORD = 70103L;
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;
    private static RedisTenantGateStore gates;

    @BeforeAll
    static void connect() {
        ItInfra.prepare(TenantGateRedisIT.class, true);
        connections = new LettuceConnectionFactory(adminConfig());
        connections.afterPropertiesSet();
        connections.start();
        redis = new StringRedisTemplate(connections);
        gates = new RedisTenantGateStore(redis);
    }

    @AfterAll
    static void disconnect() {
        if (connections != null) connections.destroy();
    }

    @BeforeEach
    void resetKeys() {
        redis.delete(List.of(key(TENANT_A), key(TENANT_B)));
    }

    @Test
    void missingRecordIsUnavailableUntilPublished() {
        assertThat(gates.read(TENANT_A)).isEqualTo(TenantGateState.unavailable());
        assertThat(gates.read(TENANT_A).needsResolve()).isTrue();
        assertThat(gates.read(TENANT_A).permitsService()).isFalse();

        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 7, 1))).isTrue();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.ENABLED, 7, 1));
        assertThat(gates.read(TENANT_A).needsResolve()).isFalse();
    }

    @Test
    void statusChangeBlocksBeforeCommitAndPublishesAfterIt() {
        // 行锁内以读到的租户行（代次 3）预阻断：进行中的变更对读者立即生效
        gates.block(TENANT_A, state(Status.ENABLED, 7, 3));
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.BLOCKED, 7, 3));
        assertThat(gates.read(TENANT_A).permitsService()).isFalse();
        assertThat(gates.read(TENANT_A).needsResolve()).isTrue();

        // 提交后的停用事实代次更大，覆盖预阻断
        assertThat(gates.publish(TENANT_A, state(Status.DISABLED, 8, 4))).isTrue();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.DISABLED, 8, 4));

        gates.block(TENANT_A, state(Status.DISABLED, 8, 4));
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 8, 5))).isTrue();
        assertThat(gates.read(TENANT_A).permitsSession(7)).isFalse();
        assertThat(gates.read(TENANT_A).permitsSession(8)).isTrue();
    }

    @Test
    void publicationOfAnOlderOrEqualRevisionIsRejected() {
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 5))).isTrue();
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 5))).isFalse();
        assertThat(gates.publish(TENANT_A, state(Status.DISABLED, 2, 5))).isFalse();
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 4))).isFalse();
        assertThat(gates.publish(TENANT_A, state(Status.DISABLED, 2, 4))).isFalse();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.ENABLED, 1, 5));
    }

    @Test
    void blockReplacesAnyRecordAndUnlockedReaderCannotClearItAtTheSameRevision() {
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 5))).isTrue();
        gates.block(TENANT_A, state(Status.ENABLED, 1, 5));
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.BLOCKED, 1, 5));

        // 读路径回源不持行锁：同代次事实可能早于进行中的变更，不得清除预阻断
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 5))).isFalse();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.BLOCKED, 1, 5));
    }

    @Test
    void repairReplacesALeftoverBlockButNeverANewerRecord() {
        gates.block(TENANT_A, state(Status.ENABLED, 1, 5));
        assertThat(gates.repair(TENANT_A, state(Status.ENABLED, 1, 5))).isTrue();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.ENABLED, 1, 5));

        gates.block(TENANT_A, state(Status.ENABLED, 1, 6));
        assertThat(gates.repair(TENANT_A, state(Status.ENABLED, 1, 5))).isFalse();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.BLOCKED, 1, 6));
    }

    @Test
    void malformedRecordsNeverPermitAndAreReplacedByTheResolvedFact() {
        for (String wire : List.of("", "ENABLED|1", "ENABLED|token|1", "0123abcd|ENABLED|token|1",
            "UNKNOWN|1|1", "enabled|1|1", "ENABLED|1|1|extra", "ENABLED|0|1", "ENABLED|1|0",
            "ENABLED||1", "ENABLED|01|1", "ENABLED| 1|1", " ENABLED|1|1", "ENABLED|1|9223372036854775808",
            "BLOCKED|1|0")) {
            redis.opsForValue().set(key(TENANT_A), wire);
            assertThat(gates.read(TENANT_A)).as(wire).isEqualTo(TenantGateState.unavailable());
            assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 1))).as(wire).isTrue();
            redis.delete(key(TENANT_A));
        }
    }

    @Test
    void recordOfAnotherRedisTypeIsMalformedAndIsReplacedOnResolve() {
        redis.opsForHash().put(key(TENANT_A), "invalid", "record");
        assertThat(gates.read(TENANT_A)).isEqualTo(TenantGateState.unavailable());
        assertThat(gates.read(TENANT_A).needsResolve()).isTrue();

        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 3, 1))).isTrue();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.ENABLED, 3, 1));
    }

    @Test
    void revisionsAndEpochsBeyondDoublePrecisionCompareExactly() {
        long exact = 9007199254740993L;
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, exact, exact))).isTrue();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.ENABLED, exact, exact));
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, exact, exact - 1))).isFalse();
        assertThat(gates.publish(TENANT_A, state(Status.DISABLED, exact + 1, exact + 1))).isTrue();
        assertThat(gates.read(TENANT_A)).isEqualTo(state(Status.DISABLED, exact + 1, exact + 1));

        // 先比位数再逐位比较：10 大于 9（按字符串比较会得出相反结论）
        assertThat(gates.publish(TENANT_B, state(Status.ENABLED, 1, 9))).isTrue();
        assertThat(gates.publish(TENANT_B, state(Status.ENABLED, 1, 10))).isTrue();
        assertThat(gates.publish(TENANT_B, state(Status.ENABLED, 1, 10))).isFalse();
    }

    @Test
    void everyWriteCarriesTheConfiguredTtlAndTheRecordExpires() throws InterruptedException {
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 1, 1))).isTrue();
        assertThat(redis.getExpire(key(TENANT_A), TimeUnit.MILLISECONDS)).isGreaterThan(15_000L).isLessThanOrEqualTo(20_000L);

        var shortLived = new RedisTenantGateStore(redis, Duration.ofMillis(300));
        assertThat(shortLived.publish(TENANT_B, state(Status.ENABLED, 1, 1))).isTrue();
        assertThat(redis.getExpire(key(TENANT_B), TimeUnit.MILLISECONDS)).isGreaterThan(0L).isLessThanOrEqualTo(300L);
        shortLived.block(TENANT_B, state(Status.ENABLED, 1, 2));
        assertThat(redis.getExpire(key(TENANT_B), TimeUnit.MILLISECONDS)).isGreaterThan(0L).isLessThanOrEqualTo(300L);

        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (redis.hasKey(key(TENANT_B)) && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(redis.hasKey(key(TENANT_B))).isFalse();
        assertThat(gates.read(TENANT_B)).isEqualTo(TenantGateState.unavailable());
    }

    @Test
    void readAllReturnsPresentRecordsAndReportsCorruptOnesForRepair() {
        assertThat(gates.publish(TENANT_A, state(Status.ENABLED, 3, 2))).isTrue();

        // 重复租户只读一次；没有记录的租户不出现在结果中
        assertThat(gates.readAll(List.of())).isEmpty();
        Map<Long, TenantGateState> present = gates.readAll(List.of(TENANT_A, TENANT_WITHOUT_RECORD, TENANT_A));
        assertThat(present).containsOnlyKeys(TENANT_A).containsEntry(TENANT_A, state(Status.ENABLED, 3, 2));
        assertThatThrownBy(() -> present.put(TENANT_B, state(Status.ENABLED, 1, 1)))
            .isInstanceOf(UnsupportedOperationException.class);

        // 单个坏记录不拖垮整页读取：类型不符或格式非法都以 UNAVAILABLE 上报，修复流程据以替换
        redis.opsForHash().put(key(TENANT_B), "invalid", "record");
        Map<Long, TenantGateState> corrupt = gates.readAll(List.of(TENANT_A, TENANT_B, TENANT_WITHOUT_RECORD));
        assertThat(corrupt).containsOnlyKeys(TENANT_A, TENANT_B);
        assertThat(corrupt.get(TENANT_A)).isEqualTo(state(Status.ENABLED, 3, 2));
        assertThat(corrupt.get(TENANT_B)).isEqualTo(TenantGateState.unavailable());
        assertThat(gates.repair(TENANT_B, state(Status.ENABLED, 1, 1))).isTrue();

        redis.opsForValue().set(key(TENANT_B), "not-a-gate-record");
        assertThat(gates.readAll(List.of(TENANT_A, TENANT_B, TENANT_WITHOUT_RECORD)))
            .containsOnlyKeys(TENANT_A, TENANT_B)
            .containsEntry(TENANT_B, TenantGateState.unavailable());
    }

    @Test
    void protocolRunsUnderAnAclThatDeniesInfoAndEveryKeyOutsideTheGatePattern() {
        String user = "t167-gate-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "Gate-pass-123";
        // 受限账号的形态取公有云托管 Redis：禁用 INFO，只放行门禁键
        try (var admin = io.lettuce.core.RedisClient.create(adminUri()).connect()) {
            admin.sync().aclSetuser(user, io.lettuce.core.AclSetuserArgs.Builder.on()
                .addPassword(password).keyPattern("access:tenant-gate:*").allCommands()
                .removeCommand(io.lettuce.core.protocol.CommandType.INFO));
            try {
                RedisStandaloneConfiguration restricted = adminConfig();
                restricted.setUsername(user);
                restricted.setPassword(password);
                LettuceConnectionFactory limited = new LettuceConnectionFactory(restricted);
                try {
                    limited.afterPropertiesSet();
                    limited.start();
                    StringRedisTemplate tenantScope = new StringRedisTemplate(limited);
                    assertThatThrownBy(() -> tenantScope.execute(
                        (RedisCallback<Object>) connection -> connection.execute("INFO")))
                        .rootCause().hasMessageContaining("NOPERM");
                    assertThatThrownBy(() -> tenantScope.opsForValue().get("outside:" + user))
                        .rootCause().hasMessageContaining("NOPERM");

                    var restrictedStore = new RedisTenantGateStore(tenantScope);
                    assertThat(restrictedStore.publish(TENANT_A, state(Status.ENABLED, 1, 1))).isTrue();
                    restrictedStore.block(TENANT_A, state(Status.ENABLED, 1, 1));
                    assertThat(restrictedStore.repair(TENANT_A, state(Status.ENABLED, 1, 1))).isTrue();
                    assertThat(restrictedStore.readAll(List.of(TENANT_A)))
                        .containsEntry(TENANT_A, state(Status.ENABLED, 1, 1));
                    assertThat(restrictedStore.read(TENANT_A)).isEqualTo(state(Status.ENABLED, 1, 1));
                } finally {
                    limited.destroy();
                }
            } finally {
                admin.sync().aclDeluser(user);
            }
        }
    }

    private static io.lettuce.core.RedisURI adminUri() {
        return io.lettuce.core.RedisURI.Builder.redis(ItInfra.redisHost(), ItInfra.redisPort())
            .withPassword(ItInfra.REDIS_TEST_PASSWORD.toCharArray())
            .withDatabase(ItInfra.redisDatabase(TenantGateRedisIT.class)).build();
    }

    private static RedisStandaloneConfiguration adminConfig() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(ItInfra.redisHost(), ItInfra.redisPort());
        config.setPassword(ItInfra.REDIS_TEST_PASSWORD);
        config.setDatabase(ItInfra.redisDatabase(TenantGateRedisIT.class));
        return config;
    }

    private static String key(long tenantId) {
        return TenantGateProtocol.key(tenantId);
    }

    private static TenantGateState state(Status status, long epoch, long revision) {
        return new TenantGateState(status, epoch, revision);
    }
}
