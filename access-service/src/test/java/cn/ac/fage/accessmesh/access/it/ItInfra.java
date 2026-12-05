package cn.ac.fage.accessmesh.access.it;

import cn.ac.fage.accessmesh.testsupport.PgTestInfra;
import cn.ac.fage.accessmesh.testsupport.TestForkSlot;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import org.flywaydb.core.Flyway;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Access test facade: caller-owned IAM schema/seed and fork-isolated Redis databases.
 * PG lifecycle and fork allocation are shared with example; each test class still owns its context.
 * The IAM template is built by the same Flyway migration the application runs at startup
 * (T-ACCESS-163); template clones carry {@code flyway_schema_history}, so a booting context only
 * validates the checksum. Redis indexes wrap within the fork segment, so completed contexts must not
 * write in the background. Pub/sub remains global across logical databases; existing isolated-test
 * boundaries still apply.
 */
public final class ItInfra {
    public static final String REDIS_TEST_PASSWORD = "accessmesh-test";
    public static final String PG_USERNAME = PgTestInfra.USERNAME;
    public static final String PG_PASSWORD = PgTestInfra.PASSWORD;
    private static final PgTestInfra PG = new PgTestInfra("access", ItInfra::migrate,
        "SELECT initialize_tenant_baseline(1)");
    private static final int REDIS_INDEX_BASE = (TestForkSlot.number() - 1) * 16 + 1;
    private static final int REDIS_INDEX_MAX = TestForkSlot.number() * 16 - 1;
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
        .withCommand("redis-server", "--requirepass", REDIS_TEST_PASSWORD, "--databases", "64")
        .withExposedPorts(6379).withReuse(true);
    private static final AtomicInteger REDIS_INDEX_SEQ = new AtomicInteger();
    private static final Map<Class<?>, Integer> REDIS_BINDINGS = new HashMap<>();

    private ItInfra() {}

    public static void register(DynamicPropertyRegistry registry, Class<?> testClass) {
        register(registry, testClass, true);
    }

    public static void register(DynamicPropertyRegistry registry, Class<?> testClass, boolean fromTemplate) {
        prepare(testClass, fromTemplate);
        PG.register(registry, testClass, fromTemplate);
        registerRedis(registry, testClass);
        if (!fromTemplate) {
            // 空库自建局部表通道：库内只有测试手建的表、没有迁移历史，应用侧 Flyway 自动迁移
            // 必须关闭（否则启动即报「非空 schema 无迁移历史」fail-fast）
            registry.add("spring.flyway.enabled", () -> "false");
        }
    }

    /**
     * 空库应用建库通道：不预置任何结构，由被测上下文启动时的 Flyway 自动迁移建成完整结构
     * （不种租户基线——需要租户 1 基线的用例走模板克隆通道）。
     */
    public static void registerEmptyDatabase(DynamicPropertyRegistry registry, Class<?> testClass) {
        prepare(testClass, false);
        PG.register(registry, testClass, false);
        registerRedis(registry, testClass);
    }

    private static void registerRedis(DynamicPropertyRegistry registry, Class<?> testClass) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> REDIS_TEST_PASSWORD);
        registry.add("spring.data.redis.database", () -> redisDatabase(testClass));
    }

    public static synchronized void prepare(Class<?> testClass, boolean fromTemplate) {
        PG.prepare(testClass, fromTemplate);
        startRedis();
        REDIS_BINDINGS.computeIfAbsent(testClass, ignored -> acquireRedisDatabase());
    }

    public static String jdbcUrl(Class<?> testClass) { return PG.jdbcUrl(testClass); }
    public static String username() { return PG_USERNAME; }
    public static String password() { return PG_PASSWORD; }
    public static String redisHost() { return REDIS.getHost(); }
    public static int redisPort() { return REDIS.getMappedPort(6379); }

    public static synchronized int redisDatabase(Class<?> testClass) {
        Integer database = REDIS_BINDINGS.get(testClass);
        if (database == null) throw new IllegalStateException("Unregistered ItInfra class: " + testClass.getName());
        return database;
    }

    public static synchronized String createStandaloneDatabase(String nameHint) {
        String url = PG.createStandaloneDatabase(nameHint);
        startRedis();
        return url;
    }

    /**
     * 在空库上执行应用的 Flyway 迁移（classpath:db/migration，与应用启动自动迁移同脚本同版本）。
     *
     * @return 本次实际执行的迁移数（空库首跑为 1，已迁移库校验通过为 0）
     */
    public static int migrate(String jdbcUrl) {
        return Flyway.configure().dataSource(jdbcUrl, PG_USERNAME, PG_PASSWORD).load().migrate()
            .migrationsExecuted;
    }

    private static void startRedis() {
        if (!REDIS.isRunning()) REDIS.start();
    }

    private static int acquireRedisDatabase() {
        int index = REDIS_INDEX_SEQ.updateAndGet(
            i -> (i >= REDIS_INDEX_MAX || i < REDIS_INDEX_BASE) ? REDIS_INDEX_BASE : i + 1);
        RedisURI uri = RedisURI.builder().withHost(REDIS.getHost()).withPort(REDIS.getMappedPort(6379))
            .withPassword(REDIS_TEST_PASSWORD.toCharArray()).withDatabase(index).build();
        RedisClient client = RedisClient.create(uri);
        try (StatefulRedisConnection<String, String> connection = client.connect()) {
            connection.sync().flushdb();
        } finally {
            client.shutdown();
        }
        return index;
    }
}
