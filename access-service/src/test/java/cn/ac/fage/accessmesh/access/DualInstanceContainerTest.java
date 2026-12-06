package cn.ac.fage.accessmesh.access;

import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 双实例共享 PostgreSQL/Redis 容器测试（T-ACCESS-011 验收 9）。
 * <p>
 * 同 JVM 内以 {@link SpringApplication} 启动两个完整 access-service
 * ApplicationContext（实例 A 为标准 @SpringBootTest 上下文、实例 B 为手工启动上下文），
 * 共享同一容器 PostgreSQL 与 Redis：每个上下文拥有独立 Redisson 客户端，
 * 共同指向同一库表与键空间——即「两个实例」的最小真实形态。
 * </p>
 * <p>
 * 覆盖：缓存跨实例共享与失效可见（共享 L2，access-service 目录一律 L2_ONLY）。
 * 动态任务设施及其并发抢占、租约过期接管用例已随 T-ACCESS-165 移除。
 * Docker 可用时运行；本机无 Docker 自动跳过（CI 豁免口径）。
 * </p>
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
// T-ACCESS-030 fork 并行下独占：本类启动真实端口服务实例并共享 Redis 键空间，@Isolated 串行化同 fork 内邻类
@Isolated("双实例独占：真实端口 + 共享 Redis 键空间")
class DualInstanceContainerTest {

    private static final Long TENANT_ID = 1L;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        // 空库通道（fromTemplate=false）：两个实例只验证缓存跨实例共享，不依赖任何库表
        ItInfra.register(registry, DualInstanceContainerTest.class, false);
    }

    /** 实例 B：独立 ApplicationContext，与实例 A 共享同一容器 PG/Redis。 */
    static ConfigurableApplicationContext instanceB;

    // 实例 A（标准测试上下文）
    @Autowired
    private CacheService cacheServiceA;

    private CacheService cacheServiceB;

    @BeforeAll
    static void initSchemaAndBootSecondInstance() {
        // @BeforeAll 先于 Spring 上下文装配执行：先占位建库（空库，register 复用同一绑定）
        ItInfra.prepare(DualInstanceContainerTest.class, false);
        SpringApplication app = new SpringApplication(AccessServiceApplication.class);
        app.setAdditionalProfiles("test");
        // 必须以命令行参数注入容器地址：setDefaultProperties 优先级最低，
        // 会被 application.yml 的 127.0.0.1 本机地址压过（评审修复）；
        // 命令行参数优先级高于 ConfigData，实例 B 才会真正连接容器
        instanceB = app.run(
            "--spring.datasource.url=" + ItInfra.jdbcUrl(DualInstanceContainerTest.class),
            "--spring.datasource.username=" + ItInfra.username(),
            "--spring.datasource.password=" + ItInfra.password(),
            "--spring.datasource.driver-class-name=org.postgresql.Driver",
            "--spring.data.redis.host=" + ItInfra.redisHost(),
            "--spring.data.redis.port=" + ItInfra.redisPort(),
            "--spring.data.redis.password=" + ItInfra.REDIS_TEST_PASSWORD,
            // 实例 B 必须与实例 A 同 Redis 逻辑库索引：双实例共享键空间是本测试的前提
            "--spring.data.redis.database=" + ItInfra.redisDatabase(DualInstanceContainerTest.class),
            // 与实例 A 的空库通道一致：库内无迁移历史，关闭应用侧 Flyway
            "--spring.flyway.enabled=false");
    }

    @AfterAll
    static void closeSecondInstance() {
        if (instanceB != null) {
            instanceB.close();
        }
    }

    @BeforeEach
    void fetchInstanceBeans() {
        cacheServiceB = instanceB.getBean(CacheService.class);
    }

    @Test
    @DisplayName("跨实例缓存：A 写入 B 可读（共享 L2），A 失效后 B 立即读到 null（失效即删共享 L2 键）")
    void crossInstanceCache_sharedL2EvictVisibleToOtherInstance() {
        Object key = "dual-instance-probe";
        // 以活条目 ORG_VISIBILITY 验证同一机制（跨实例 L2 共享 + 失效跨实例可见）。
        // access-service 目录一律 L2_ONLY（T-ACCESS-166）——无本地副本，失效即删共享 L2 键，
        // 不依赖广播，因而直接同步断言
        Set<Long> value = Set.of(11L, 12L, 13L);

        // 实例 A 写入共享 L2；实例 B 读到
        cacheServiceA.put(AccessCacheCatalog.ORG_VISIBILITY, TENANT_ID, key, value);
        Set<Long> seenByB = cacheServiceB.get(AccessCacheCatalog.ORG_VISIBILITY, TENANT_ID, key);
        assertThat(seenByB).as("实例 B 必须经共享 Redis L2 读到实例 A 写入的值")
            .containsExactlyInAnyOrderElementsOf(value);

        // 实例 A 失效：删除共享 L2 键，实例 B 再读即 null（L2_ONLY 无本地副本，同步可见）
        cacheServiceA.evict(AccessCacheCatalog.ORG_VISIBILITY, TENANT_ID, key);
        assertThat(cacheServiceB.get(AccessCacheCatalog.ORG_VISIBILITY, TENANT_ID, key))
            .as("A 失效后 B 必须立即读到 null——L2_ONLY 失效删除共享键，全实例可见").isNull();
        assertThat(cacheServiceA.get(AccessCacheCatalog.ORG_VISIBILITY, TENANT_ID, key)).isNull();
    }
}
