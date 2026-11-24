package cn.ac.fage.accessmesh.access.menu.service.impl;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.EvaluationCoverage;
import cn.ac.fage.accessmesh.access.engine.query.GrantSetResult;
import cn.ac.fage.accessmesh.access.engine.query.QueryExecutionEngine;
import cn.ac.fage.accessmesh.access.engine.query.QueryExecutionException;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.engine.query.QueryResult;
import cn.ac.fage.accessmesh.access.engine.service.PermissionViewAppService;
import cn.ac.fage.accessmesh.access.engine.service.impl.PermissionViewAppServiceImpl;
import cn.ac.fage.accessmesh.access.engine.util.PermViewAssembler;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.menu.dto.projection.MenuProjection;
import cn.ac.fage.accessmesh.access.menu.dto.resp.UserMenuResp;
import cn.ac.fage.accessmesh.access.menu.mapper.UserMenuQueryMapper;
import cn.ac.fage.accessmesh.access.menu.service.UserMenuQueryAppService;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * 用户菜单聚合查询在真实事务代理下的读取失败表达。
 * <p>
 * {@link PermissionViewAppServiceImpl} 带类级事务注解：它的读取失败会把外层事务标记为只能回滚，
 * 外层捕获异常后正常返回，提交时仍抛 {@code UnexpectedRollbackException}。mock 协作者的单测
 * 看不到这一层，本类用真实 bean、真实事务代理锁住「读取失败抛出的是原始异常」。
 * 数据访问全部 mock，H2 只承载事务的开始、提交与回滚，不证明数据库语义。
 * </p>
 */
class UserMenuQueryAppServiceTransactionTest {

    private static final Long TENANT = 1L;
    private static final Long USER = 100L;
    private static final String SUBJECT = LocalProjectionOwner.SUBJECT_LOCAL_USER;
    private static final Long ABSTRACT_USER = 9000L;

    private static AnnotationConfigApplicationContext context;
    private static UserMenuQueryAppService userMenuQueryService;
    private static UserMenuQueryMapper userMenuQueryMapper;
    private static SubjectDomainService subjectDomainService;
    private static TypeResolutionService typeResolutionService;
    private static QueryExecutionEngine queryEngine;

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Config {

        @Bean
        DataSource dataSource() {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setUrl("jdbc:h2:mem:user-menu-read-failure;DB_CLOSE_DELAY=-1");
            return dataSource;
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        UserMenuQueryMapper userMenuQueryMapper() {
            return mock(UserMenuQueryMapper.class);
        }

        @Bean
        SubjectDomainService subjectDomainService() {
            return mock(SubjectDomainService.class);
        }

        @Bean
        TypeResolutionService typeResolutionService() {
            return mock(TypeResolutionService.class);
        }

        @Bean
        ResourceEntityMapper resourceEntityMapper() {
            return mock(ResourceEntityMapper.class);
        }

        @Bean
        QueryExecutionEngine queryEngine() {
            return mock(QueryExecutionEngine.class);
        }

        @Bean
        QueryGate queryGate() {
            return mock(QueryGate.class);
        }

        @Bean
        PermViewAssembler permViewAssembler() {
            return mock(PermViewAssembler.class);
        }

        @Bean
        PermissionViewAppService permissionViewAppService(ResourceEntityMapper resourceEntityMapper,
                                                         TypeResolutionService typeResolutionService,
                                                         QueryExecutionEngine queryEngine,
                                                         QueryGate queryGate,
                                                         PermViewAssembler permViewAssembler) {
            return new PermissionViewAppServiceImpl(resourceEntityMapper, typeResolutionService,
                queryEngine, queryGate, permViewAssembler);
        }

        @Bean
        UserMenuQueryAppService userMenuQueryAppService(UserMenuQueryMapper userMenuQueryMapper,
                                                        SubjectDomainService subjectDomainService,
                                                        PermissionViewAppService permissionViewAppService,
                                                        TypeResolutionService typeResolutionService) {
            return new UserMenuQueryAppServiceImpl(userMenuQueryMapper, subjectDomainService,
                permissionViewAppService, typeResolutionService);
        }
    }

    @BeforeAll
    static void startContext() {
        context = new AnnotationConfigApplicationContext(Config.class);
        userMenuQueryService = context.getBean(UserMenuQueryAppService.class);
        userMenuQueryMapper = context.getBean(UserMenuQueryMapper.class);
        subjectDomainService = context.getBean(SubjectDomainService.class);
        typeResolutionService = context.getBean(TypeResolutionService.class);
        queryEngine = context.getBean(QueryExecutionEngine.class);
    }

    @AfterAll
    static void closeContext() {
        context.close();
    }

    @BeforeEach
    void resetCollaborators() {
        reset(userMenuQueryMapper, subjectDomainService, typeResolutionService, queryEngine);
        TenantContextHolder.setTenantId(TENANT);
        when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
            new MenuProjection(1L, null, "MENU", "首页", "/welcome", "ep/home-filled", 0, 1, null, null),
            new MenuProjection(2L, null, "MENU", "业务菜单", "/system/user", "ep/user", 1, 1, "USER", null)));
    }

    @AfterEach
    void clearTenant() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("权限码读取经事务代理失败：抛出的是原始异常")
    void shouldPropagateOriginalFailure_whenPermissionCodesReadFails() {
        QueryExecutionException failure = stubProjectedUser();

        when(queryEngine.execute(any())).thenThrow(failure);

        assertThatThrownBy(() -> userMenuQueryService.buildUserMenuTree(USER)).isSameAs(failure);
    }

    @Test
    @DisplayName("权限码读取成功后资源访问读取失败：抛出的是原始异常")
    void shouldPropagateOriginalFailure_whenResourceAccessReadFailsAfterPermissionCodesSucceed() {
        QueryExecutionException failure = stubProjectedUser();

        when(queryEngine.execute(any()))
            .thenAnswer(ignored -> noRoleResult())
            .thenThrow(failure);

        assertThatThrownBy(() -> userMenuQueryService.buildUserMenuTree(USER)).isSameAs(failure);
    }

    @Test
    @DisplayName("角色与权限聚合入口的权限码读取失败：抛出的是原始异常")
    void shouldPropagateOriginalFailure_whenPermissionCodesReadFailsOnRolesAndPermissionsEntry() {
        QueryExecutionException failure = stubProjectedUser();

        when(queryEngine.execute(any())).thenThrow(failure);

        assertThatThrownBy(() -> userMenuQueryService.loadUserRolesAndPermissions(USER)).isSameAs(failure);
    }

    @Test
    @DisplayName("读取全部成功的路径经事务代理正常返回：无有效角色时只保留纯展示菜单")
    void shouldReturnPlainMenus_whenSubjectHasNoEffectiveRole() {
        stubProjectedUser();
        when(queryEngine.execute(any())).thenAnswer(ignored -> noRoleResult());

        UserMenuResp result = userMenuQueryService.buildUserMenuTree(USER);

        assertThat(leafPaths(result.menus())).containsExactly("/welcome");
        assertThat(result.roles()).isEmpty();
        assertThat(result.permissions()).isEmpty();
    }

    /** 已投影主体：组织关系为空、角色投影为空，权限视图读取会进入引擎。 */
    private QueryExecutionException stubProjectedUser() {
        when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER))).thenReturn(List.of());
        when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(ABSTRACT_USER);
        when(subjectDomainService.selectUserRoleProjections(eq(TENANT), eq(ABSTRACT_USER), any()))
            .thenReturn(List.of());
        return new QueryExecutionException("权限查询执行技术故障: test", null);
    }

    /** 引擎的「无有效角色」结果：权限视图返回空集合，不进入装配器。 */
    private static QueryResult noRoleResult() {
        GrantSetResult grantSet = new GrantSetResult("view", GrantSetResult.CollectionStatus.NO_ROLE,
            mock(EvaluationCoverage.class), null);
        return new QueryResult("exec-1", LocalDateTime.now(), List.of(grantSet));
    }

    private static List<String> leafPaths(List<UserMenuResp.MenuRouteItem> items) {
        List<String> paths = new ArrayList<>();
        for (UserMenuResp.MenuRouteItem item : items) {
            if (item.children() != null && !item.children().isEmpty()) {
                paths.addAll(leafPaths(item.children()));
            } else {
                paths.add(item.path());
            }
        }
        return paths;
    }
}
