package cn.ac.fage.accessmesh.access.schema;

import cn.ac.fage.accessmesh.access.AccessServiceApplication;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 应用连接空库启动：Flyway 在 Spring 上下文启动路径上自动迁移（T-ACCESS-163）。
 * <p>
 * 模板克隆通道由 ItInfra 预先建好结构，覆盖不到「空库 + 应用自身迁移」；本类走空库通道，
 * 被测对象是应用按 application.yml 装配出的 {@link Flyway} 在空库上的首次迁移、基线函数
 * 可用性、重复迁移只校验零执行，以及两种 fail-fast：旧库（非空且无迁移历史）与迁移脚本被
 * 改写（checksum 漂移）后带着已迁移库启动。
 * Docker 不可用时自动跳过，不构成空库启动已验证。
 * </p>
 */
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class FlywayEmptyDatabaseBootPgIT {

    private static final String HISTORY = "flyway_schema_history";

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.registerEmptyDatabase(registry, FlywayEmptyDatabaseBootPgIT.class);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Flyway flyway;

    @Test
    @DisplayName("空库启动：Flyway 自动执行 V1，记录迁移历史，且不创建任何租户数据")
    void shouldMigrateEmptyDatabaseOnBoot() {
        assertThat(jdbc.queryForList("SELECT version || ':' || script || ':' || success FROM " + HISTORY
            + " ORDER BY installed_rank", String.class))
            .containsExactly("1:V1__init_schema.sql:true");
        assertThat(jdbc.queryForObject("SELECT checksum IS NOT NULL FROM " + HISTORY
            + " WHERE version = '1'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject(
            "SELECT to_regprocedure('initialize_tenant_baseline(bigint)') IS NOT NULL", Boolean.class))
            .as("基线函数必须随迁移建成").isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM type_definition WHERE tenant_id = 1", Long.class))
            .as("迁移只建结构与函数，不种租户基线（租户 1 在本类从不显式初始化）").isZero();
    }

    @Test
    @DisplayName("启动后租户基线函数可显式调用，只为入参租户种入类型种子")
    void shouldKeepBaselineFunctionCallableAfterBoot() {
        // 用租户 27：与上一用例断言的「租户 1 无种子」互不依赖执行顺序
        jdbc.execute("SELECT initialize_tenant_baseline(27)");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM type_definition WHERE tenant_id = 27", Long.class))
            .isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM type_definition WHERE tenant_id = 1", Long.class))
            .isZero();
    }

    @Test
    @DisplayName("重复迁移（等价于再次启动）只校验 checksum，零执行")
    void shouldValidateOnlyOnSecondRun() {
        long historyRows = jdbc.queryForObject("SELECT count(*) FROM " + HISTORY, Long.class);

        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + HISTORY, Long.class)).isEqualTo(historyRows);
    }

    @Test
    @DisplayName("应用装配的 Flyway 配置：启动校验迁移、不自动 baseline 收编旧库")
    void shouldValidateOnMigrateAndRefuseBaselineByConfig() {
        var configuration = flyway.getConfiguration();

        assertThat(configuration.isValidateOnMigrate()).as("validate-on-migrate").isTrue();
        assertThat(configuration.isBaselineOnMigrate()).as("baseline-on-migrate").isFalse();
        assertThat(configuration.getLocations()).extracting(Object::toString).contains("classpath:db/migration");
    }

    @Test
    @DisplayName("旧库（非空且无迁移历史）启动 fail-fast，不被自动 baseline 收编")
    void shouldFailFastWhenLegacySchemaHasNoMigrationHistory() throws Exception {
        String legacyUrl = ItInfra.createStandaloneDatabase("flyway_legacy_schema");
        try (var connection = DriverManager.getConnection(legacyUrl, ItInfra.username(), ItInfra.password());
             var statement = connection.createStatement()) {
            // 模拟切换 Flyway 之前手工执行 DDL 的库：有表、没有 flyway_schema_history
            statement.execute("CREATE TABLE legacy_marker (id BIGINT PRIMARY KEY)");
        }

        assertThatThrownBy(() -> boot(legacyUrl))
            .hasStackTraceContaining("no schema history table");
    }

    @Test
    @DisplayName("迁移脚本被改写（checksum 漂移）后，已迁移库启动 fail-fast")
    void shouldFailFastWhenMigrationChecksumDrifts(@TempDir Path driftedMigration) throws IOException {
        String driftedUrl = ItInfra.createStandaloneDatabase("flyway_drifted_schema");
        ItInfra.migrate(driftedUrl);
        // 同名迁移脚本追加一行注释：内容变化即 checksum 变化，模拟「重写 V1 后带着旧库启动」
        Path script = driftedMigration.resolve("V1__init_schema.sql");
        try (InputStream original = getClass().getResourceAsStream("/db/migration/V1__init_schema.sql")) {
            Files.copy(Objects.requireNonNull(original, "打包的迁移脚本必须在类路径上"), script);
        }
        Files.writeString(script, Files.readString(script) + "\n-- checksum drift probe\n",
            StandardOpenOption.APPEND);

        assertThatThrownBy(() -> boot(driftedUrl,
            "--spring.flyway.locations=filesystem:" + driftedMigration.toString().replace('\\', '/')))
            .hasStackTraceContaining("checksum");
    }

    /**
     * 以完整应用形态启动一个独立上下文（命令行参数注入容器地址与 Redis 逻辑库，同
     * DualInstanceContainerTest 手工实例的注入方式）：成功则关闭返回，旧库应在启动阶段抛出。
     */
    private static void boot(String jdbcUrl, String... extraArgs) {
        List<String> args = new ArrayList<>(List.of(
            "--spring.datasource.url=" + jdbcUrl,
            "--spring.datasource.username=" + ItInfra.username(),
            "--spring.datasource.password=" + ItInfra.password(),
            "--spring.datasource.driver-class-name=org.postgresql.Driver",
            "--spring.data.redis.host=" + ItInfra.redisHost(),
            "--spring.data.redis.port=" + ItInfra.redisPort(),
            "--spring.data.redis.password=" + ItInfra.REDIS_TEST_PASSWORD,
            "--spring.data.redis.database=" + ItInfra.redisDatabase(FlywayEmptyDatabaseBootPgIT.class),
            // 手工实例的端口显式随机化：fail-fast 未触发时不与并行 fork 的固定端口实例抢 9100
            "--server.port=0",
            "--management.server.port=0"));
        args.addAll(List.of(extraArgs));
        SpringApplication app = new SpringApplication(AccessServiceApplication.class);
        app.setAdditionalProfiles("test");
        try (var ignored = app.run(args.toArray(String[]::new))) {
            // 启动结果即断言对象：无需交互
        }
    }
}
