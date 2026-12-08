package cn.ac.fage.accessmesh.access.it;

import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Shared Spring Boot context base for standard {@code access-service} PostgreSQL/Redis integration tests.
 *
 * <p>Subclasses that use the standard Flyway template database, have no {@code @MockitoBean}/{@code @MockBean}
 * overrides, and require no bespoke Spring property overrides can extend this class instead of booting an
 * isolated Spring context per class. Within each Surefire fork JVM, Spring caches one context;
 * {@link SharedPgItResetListener} restores the shared database (via {@code TRUNCATE ... RESTART IDENTITY CASCADE}
 * plus {@code initialize_tenant_baseline(1)}) and flushes the shared Redis logical DB before each class.
 *
 * <p>Do NOT add {@code @DirtiesContext}, {@code @DynamicPropertySource}, or {@code @TestPropertySource}
 * on subclasses — doing so breaks Spring's context cache key and defeats context reuse.
 */
@Tag("testcontainers")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@TestExecutionListeners(
    value = SharedPgItResetListener.class,
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS
)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false",
    "access.tenant.gate-repair.enabled=false",
    "access.platform.bootstrap.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN"
})
public abstract class SharedPgItBase {

    /** Matches {@code application-test.yml} defaults so MockMvc tests share one Spring context. */
    protected static final String TEST_JWT_SECRET = "test-jwt-secret-for-access-service";
    protected static final String TEST_SIGNATURE_SECRET = "test-signature-secret-for-access-service";
    protected static final String TEST_INTERNAL_SECRET = "test-internal-secret-for-access-service";

    @DynamicPropertySource
    static void registerSharedInfra(DynamicPropertyRegistry registry) {
        ItInfra.registerShared(registry);
    }

    /**
     * 目标角色的当前授权版本：{@code apply-grant-plan} 必填 {@code expectedGrantVersion}（T-ACCESS-171），
     * 与授权页「读取后提交」同源；无版本行视为 0。按角色类型与外部标识定位，调用方在构造请求体时读取。
     */
    protected static long grantVersionOf(JdbcTemplate jdbc, Long tenantId, String roleTypeCode,
                                        String roleExternalId) {
        return jdbc.queryForObject(
            "SELECT coalesce((SELECT v.grant_version FROM role_grant_version v"
                + " JOIN abstract_role r ON r.tenant_id = v.tenant_id AND r.id = v.abstract_role_id"
                + " WHERE v.tenant_id = ? AND r.external_id = ? AND r.delete_flag = 0"
                + " AND r.role_type = (SELECT type_value FROM type_definition"
                + " WHERE tenant_id = v.tenant_id AND type_key = 'role_type' AND type_code = ?"
                + " AND delete_flag = 0)), 0)",
            Long.class, tenantId, roleExternalId, roleTypeCode);
    }
}
