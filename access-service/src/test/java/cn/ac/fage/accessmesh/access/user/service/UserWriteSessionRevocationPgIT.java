package cn.ac.fage.accessmesh.access.user.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.cache.PermInvalidationPublisher;
import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.user.dto.req.UserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateStatusReq;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserCreateResp;
import cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;

/**
 * T-ACCESS-170 停用/删除用户后的原生会话吊销（真实 Spring 事务代理 + PostgreSQL，Testcontainers；
 * Docker 不可用时自动跳过）。
 * <p>
 * 登出经 {@code @PermissionChange} 切面在事务提交后执行：{@code StpUtil.logout(userId)} 被调用时，
 * 从独立连接读取的已提交数据必须已是停用/删除后的状态（提交前调用则读到旧值，断言必红）；
 * 事务回滚（登记登出后发生异常）不得登出。{@code StpUtil} 以静态 mock 接管——真实会话存储依赖
 * Web 请求上下文，本类不构造登录态，只锁「提交后、仅提交时、恰好一次」的调用时序。
 * 旧实现（无登出通道）下 {@code StpUtil.logout} 零调用，本类必红。
 * </p>
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "JWT_SECRET_KEY=test-jwt-secret-for-session-revocation",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-session-revocation"
})
class UserWriteSessionRevocationPgIT {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 9L;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, UserWriteSessionRevocationPgIT.class);
    }

    @Autowired
    private UserWriteAppService userWriteAppService;
    @Autowired
    private JdbcTemplate jdbc;

    /** 门禁 mock（void 方法默认通过）：本类聚焦提交后登出时序。 */
    @MockitoBean
    private AdminPermissionValidator permissionValidator;

    @MockitoBean
    private PermInvalidationPublisher publisher;

    /** 管理员连续性守卫 spy：仅回滚用例在 finish 注入异常（登记登出之后、提交之前）。 */
    @MockitoSpyBean
    private TenantAdminContinuityDomainService tenantAdminContinuity;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
        // 无默认树语义：用户删除的身份目录可见范围校验不介入
        jdbc.update("DELETE FROM sys_org_tree_config WHERE tenant_id = ?", TENANT);
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("停用用户：事务提交后登出该用户，登出时独立连接已读到停用状态")
    void disablingUserShouldLogoutAfterCommit() throws SQLException {
        long userId = createEnabledUser("t170-logout-disable");
        long[] statusSeenAtLogout = {-1L};

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.logout(userId)).thenAnswer(invocation -> {
                statusSeenAtLogout[0] = committedStatus(userId);
                return null;
            });

            userWriteAppService.updateStatus(new UserUpdateStatusReq(List.of(userId), 0));

            stp.verify(() -> StpUtil.logout(userId), times(1));
        }
        assertThat(statusSeenAtLogout[0]).as("登出发生在提交之后：独立连接读到的已是停用状态").isZero();
    }

    @Test
    @DisplayName("删除用户：事务提交后登出该用户，登出时独立连接已读到软删状态")
    void deletingUserShouldLogoutAfterCommit() throws SQLException {
        long userId = createEnabledUser("t170-logout-delete");
        long[] deleteFlagSeenAtLogout = {-1L};

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.logout(userId)).thenAnswer(invocation -> {
                deleteFlagSeenAtLogout[0] = committedDeleteFlag(userId);
                return null;
            });

            userWriteAppService.deleteUser(new IdsReq(List.of(userId)));

            stp.verify(() -> StpUtil.logout(userId), times(1));
        }
        assertThat(deleteFlagSeenAtLogout[0]).as("登出发生在提交之后：独立连接读到的已是软删状态").isNotZero();
    }

    @Test
    @DisplayName("登记登出后事务回滚（守卫抛错）：不登出，用户仍为启用")
    void rolledBackDisableShouldNotLogout() throws SQLException {
        long userId = createEnabledUser("t170-logout-rollback");
        doThrow(new IllegalStateException("injected after logout registration"))
            .when(tenantAdminContinuity).finish(any());

        try (MockedStatic<StpUtil> stp = Mockito.mockStatic(StpUtil.class)) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> userWriteAppService.updateStatus(new UserUpdateStatusReq(List.of(userId), 0)));

            stp.verify(() -> StpUtil.logout(userId), never());
        }
        assertThat(committedStatus(userId)).as("回滚后用户仍为启用").isEqualTo(1L);
    }

    private long createEnabledUser(String username) {
        UserCreateResp created = userWriteAppService.createUser(
            new UserCreateReq(username, "会话吊销用户", null, null, 1, null, null));
        return created.id();
    }

    private long committedStatus(long userId) throws SQLException {
        return committedLong("SELECT status FROM sys_user WHERE tenant_id = ? AND id = ?", userId);
    }

    private long committedDeleteFlag(long userId) throws SQLException {
        return committedLong("SELECT delete_flag FROM sys_user WHERE tenant_id = ? AND id = ?", userId);
    }

    /** 绕开事务绑定连接，用独立连接读取已提交数据。 */
    private long committedLong(String sql, long userId) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                ItInfra.jdbcUrl(UserWriteSessionRevocationPgIT.class), ItInfra.username(), ItInfra.password());
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, TENANT);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("用户行应存在").isTrue();
                return rs.getLong(1);
            }
        }
    }
}
