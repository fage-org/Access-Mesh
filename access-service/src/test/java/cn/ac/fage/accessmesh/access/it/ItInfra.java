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
 *
 * <p>Supports two context modes per fork:
 * <ul>
 *   <li>Isolated mode ({@link #register(DynamicPropertyRegistry, Class)}): dedicated cloned PG DB
 *       and dedicated Redis logical DB index (from {@code REDIS_INDEX_BASE + 1 .. REDIS_INDEX_MAX}).</li>
 *   <li>Shared-context mode ({@link #registerShared(DynamicPropertyRegistry)}): one shared PG DB and
 *       one reserved Redis logical DB ({@code REDIS_INDEX_BASE}) per fork; state is reset between test
 *       classes via {@link #resetSharedState()} without restarting the Spring context.</li>
 * </ul>
 *
 * <p>When {@code -Dtest.useLocalInfra=true} is set, connects directly to a local persistent test
 * PostgreSQL and Redis instance instead of initializing Testcontainers per fork.
 */
public final class ItInfra {
    public static final String REDIS_TEST_PASSWORD = "accessmesh-test";
    public static final String PG_USERNAME = PgTestInfra.USERNAME;
    public static final String PG_PASSWORD = PgTestInfra.PASSWORD;
    private static final PgTestInfra PG = new PgTestInfra("access", ItInfra::migrate,
        "SELECT initialize_tenant_baseline(1)");
    private static final int REDIS_SHARED_INDEX = (TestForkSlot.number() - 1) * 16 + 1;
    private static final int REDIS_ISOLATED_BASE = REDIS_SHARED_INDEX + 1;
    private static final int REDIS_INDEX_MAX = TestForkSlot.number() * 16 - 1;
    private static final Object REDIS_LOCK = new Object();
    private static volatile GenericContainer<?> redisContainer;
    private static final AtomicInteger REDIS_INDEX_SEQ = new AtomicInteger();
    private static final Map<Class<?>, Integer> REDIS_BINDINGS = new HashMap<>();
    private static boolean sharedRedisPrepared;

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

    /**
     * 共享 Spring 上下文通道：同 fork 内多个标准容器测试类共用固定 PG 库与保留 Redis 逻辑库，
     * 通过类间 {@link #resetSharedState()} 恢复到与模板克隆库一致的初态，消除重复冷启动。
     */
    public static void registerShared(DynamicPropertyRegistry registry) {
        prepareShared();
        PG.registerShared(registry);
        registry.add("spring.data.redis.host", ItInfra::redisHost);
        registry.add("spring.data.redis.port", ItInfra::redisPort);
        registry.add("spring.data.redis.password", ItInfra::redisPassword);
        registry.add("spring.data.redis.database", ItInfra::sharedRedisDatabase);
    }

    public static synchronized void prepareShared() {
        PG.prepareShared();
        startRedis();
        if (!sharedRedisPrepared) {
            flushRedisDatabase(REDIS_SHARED_INDEX);
            sharedRedisPrepared = true;
        }
    }

    public static synchronized void resetSharedState() {
        prepareShared();
        PG.resetShared();
        flushRedisDatabase(REDIS_SHARED_INDEX);
    }

    public static String sharedJdbcUrl() {
        return PG.sharedJdbcUrl();
    }

    public static int sharedRedisDatabase() {
        return REDIS_SHARED_INDEX;
    }

    private static void registerRedis(DynamicPropertyRegistry registry, Class<?> testClass) {
        registry.add("spring.data.redis.host", ItInfra::redisHost);
        registry.add("spring.data.redis.port", ItInfra::redisPort);
        registry.add("spring.data.redis.password", ItInfra::redisPassword);
        registry.add("spring.data.redis.database", () -> redisDatabase(testClass));
    }

    public static synchronized void prepare(Class<?> testClass, boolean fromTemplate) {
        PG.prepare(testClass, fromTemplate);
        startRedis();
        REDIS_BINDINGS.computeIfAbsent(testClass, ignored -> acquireRedisDatabase());
    }

    public static String jdbcUrl(Class<?> testClass) { return PG.jdbcUrl(testClass); }
    public static String username() { return PgTestInfra.username(); }
    public static String password() { return PgTestInfra.password(); }
    public static String redisHost() {
        if (PgTestInfra.useLocalInfra()) {
            return prop("test.local.redis.host", "127.0.0.1");
        }
        return ensureRedisContainer().getHost();
    }
    public static int redisPort() {
        if (PgTestInfra.useLocalInfra()) {
            return Integer.parseInt(prop("test.local.redis.port", "56379"));
        }
        return ensureRedisContainer().getMappedPort(6379);
    }
    public static String redisPassword() {
        return PgTestInfra.useLocalInfra()
            ? prop("test.local.redis.password", REDIS_TEST_PASSWORD)
            : REDIS_TEST_PASSWORD;
    }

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
        return Flyway.configure().dataSource(jdbcUrl, username(), password()).load().migrate()
            .migrationsExecuted;
    }

    private static GenericContainer<?> ensureRedisContainer() {
        GenericContainer<?> container = redisContainer;
        if (container != null && container.isRunning()) {
            return container;
        }
        synchronized (REDIS_LOCK) {
            if (redisContainer == null) {
                redisContainer = new GenericContainer<>("redis:7-alpine")
                    .withCommand("redis-server", "--requirepass", REDIS_TEST_PASSWORD, "--databases", "64")
                    .withExposedPorts(6379)
                    .withReuse(true);
            }
            if (!redisContainer.isRunning()) {
                redisContainer.start();
            }
            return redisContainer;
        }
    }

    private static void startRedis() {
        if (!PgTestInfra.useLocalInfra()) {
            ensureRedisContainer();
        }
    }

    private static int acquireRedisDatabase() {
        int index = REDIS_INDEX_SEQ.updateAndGet(
            i -> (i >= REDIS_INDEX_MAX || i < REDIS_ISOLATED_BASE) ? REDIS_ISOLATED_BASE : i + 1);
        flushRedisDatabase(index);
        return index;
    }

    private static void flushRedisDatabase(int index) {
        RedisURI uri = RedisURI.builder().withHost(redisHost()).withPort(redisPort())
            .withPassword(redisPassword().toCharArray()).withDatabase(index).build();
        RedisClient client = RedisClient.create(uri);
        try (StatefulRedisConnection<String, String> connection = client.connect()) {
            connection.sync().flushdb();
        } finally {
            client.shutdown();
        }
    }

    private static String prop(String key, String fallback) {
        String value = System.getProperty(key);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }
}
