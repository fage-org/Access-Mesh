package cn.ac.fage.accessmesh.access.characterization;

import cn.ac.fage.accessmesh.access.menu.mapper.SysMenuMapper;
import cn.ac.fage.accessmesh.access.org.mapper.SysOrgMapper;
import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainServiceImpl;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.menu.dto.req.MenuCreateReq;
import cn.ac.fage.accessmesh.access.menu.dto.req.MenuUpdateReq;
import cn.ac.fage.accessmesh.access.menu.service.domain.MenuDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.menu.service.MenuWriteAppService;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.LockObserveSupport;
import cn.ac.fage.accessmesh.access.infrastructure.LockProperties;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;

/**
 * 四棵树 move 并发成环窗口与递归 CTE 遇环收敛统一加固的真实 PostgreSQL 验证
 * （T-PERM-044，Testcontainers，Docker 可用时执行）。
 * <p>
 * 方案（2026-09-04 定案，同日由 advisory lock 变更为 Redisson）：树级分布式锁
 * （RLock + watchdog 续期 + 事务 afterCompletion 释放）根治写窗口 + 递归 CTE UNION 去重
 * （subtreeHeight 深度上限）止损 + 内存递归 visited 防环。
 * 本 PgIT 用 JDBC 直接制造 2-环脏数据，锁定：
 * </p>
 * <ul>
     *   <li>四棵树的子孙递归 CTE 在 2-环上返回且结果确定（不挂死连接）</li>
 *   <li>组织/菜单祖先链内存上溯在环上返回截断链（JVM 不死循环）</li>
 *   <li>树写锁真实互斥且经事务 afterCompletion 释放（解锁不先于提交）；等待有界——
 *       持锁未释放时另一事务等待耗尽抛 LockBusyException（T-ACCESS-166）</li>
 *   <li>双线程同瞬交叉移动同一对节点：恰好一成一败，环无法落库</li>
 *   <li>删父/挂子窗口（T-ADMIN-031，Q-048）：deleteMenu 事务提交前并发 createMenu(parent)
 *       被锁串行化，指向软删父的存活孤儿无法落库</li>
 *   <li>环检测订正 SQL（与 access-service-rebuild-runbook 同源）能定位环节点</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.annotation.DirtiesContext(
    classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "JWT_SECRET_KEY=test-jwt-secret-for-tree-cycle-0123456789",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-tree-cycle"
})
class TreeCycleHardeningPgIT {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 9L;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, TreeCycleHardeningPgIT.class);
    }

    @Autowired
    private AbstractRoleMapper abstractRoleMapper;
    @Autowired
    private AbstractUserMapper abstractUserMapper;
    @Autowired
    private SubjectDomainService subjectDomainService;
    @Autowired
    private SysOrgMapper sysOrgMapper;
    @Autowired
    private SysMenuMapper sysMenuMapper;
    @Autowired
    private ResourceEntityMapper resourceEntityMapper;
    @Autowired
    private OrgDomainService orgDomainService;
    @Autowired
    private MenuDomainService menuDomainService;
    @Autowired
    private MenuWriteAppService menuWriteAppService;
    @Autowired
    private TreeWriteLockSupport treeWriteLockSupport;
    @Autowired
    private LockObserveSupport lockObservation;
    @Autowired
    private org.redisson.api.RedissonClient redissonClient;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;

    /** 门禁 mock（void 方法默认通过）：交叉移动用例不依赖操作者权限数据。 */
    @MockitoBean
    private AdminPermissionValidator permissionValidator;

    /**
     * parent 环检测订正 SQL（与 docs/design/access-service-rebuild-runbook「常见问题」表
     * 环检测条目同构——无共享常量的机械绑定，改其一须同步另一；表名按树替换）：每个节点沿
     * parent 链上溯，depth 上限 200 防 CTE 自身遇环不收敛。
     */
    private static final String MENU_CYCLE_DETECTION_SQL = """
        WITH RECURSIVE up AS (
            SELECT id, parent_id, id AS origin, 0 AS depth FROM sys_menu
            WHERE tenant_id = ? AND delete_flag = 0
            UNION ALL
            SELECT m.id, m.parent_id, up.origin, up.depth + 1 FROM sys_menu m
            JOIN up ON m.id = up.parent_id
            WHERE up.depth < 200
        )
        SELECT DISTINCT origin FROM up WHERE id = origin AND depth > 0
        """;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
        jdbcTemplate.update("DELETE FROM sys_menu WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM sys_org WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM abstract_role WHERE tenant_id = ?", TENANT);
        jdbcTemplate.update("DELETE FROM resource_entity WHERE tenant_id = ?", TENANT);
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    /** 在 sys_menu 制造 2-环（a.parent=b 且 b.parent=a），返回 [aId, bId]。 */
    private Long[] seedMenuCycle() {
        jdbcTemplate.update(
            "INSERT INTO sys_menu (tenant_id, display_name, menu_type, parent_id, status, sort_order, delete_flag)"
                + " VALUES (?, 'cycle-a', 'MENU', 0, 1, 0, 0)", TENANT);
        Long a = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_menu WHERE tenant_id = ? AND display_name = 'cycle-a'", Long.class, TENANT);
        jdbcTemplate.update(
            "INSERT INTO sys_menu (tenant_id, display_name, menu_type, parent_id, status, sort_order, delete_flag)"
                + " VALUES (?, 'cycle-b', 'MENU', ?, 1, 0, 0)", TENANT, a);
        Long b = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_menu WHERE tenant_id = ? AND display_name = 'cycle-b'", Long.class, TENANT);
        jdbcTemplate.update("UPDATE sys_menu SET parent_id = ? WHERE id = ?", b, a);
        return new Long[]{a, b};
    }

    @Test
    @DisplayName("SQL 侧：四树 2-环下子孙递归 CTE 返回且结果确定（UNION 去重自终止）")
    void recursiveCtesTerminateOnTwoNodeCycles() {
        // —— abstract_role ——
        jdbcTemplate.update(
            "INSERT INTO abstract_role (tenant_id, role_type, external_id, name, status, parent_id, delete_flag)"
                + " VALUES (?, 6, 'cyc-a', 'A', 1, NULL, 0)", TENANT);
        Long roleA = jdbcTemplate.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = 'cyc-a'", Long.class, TENANT);
        jdbcTemplate.update(
            "INSERT INTO abstract_role (tenant_id, role_type, external_id, name, status, parent_id, delete_flag)"
                + " VALUES (?, 6, 'cyc-b', 'B', 1, ?, 0)", TENANT, roleA);
        Long roleB = jdbcTemplate.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = 'cyc-b'", Long.class, TENANT);
        jdbcTemplate.update("UPDATE abstract_role SET parent_id = ? WHERE id = ?", roleB, roleA);

        assertThat(abstractRoleMapper.selectDescendantIdsBatch(TENANT, Set.of(roleA)))
            .containsExactly(roleB);

        // —— sys_org ——
        jdbcTemplate.update(
            "INSERT INTO sys_org (tenant_id, code, name, org_type, parent_id, level, status, sort_order, delete_flag)"
                + " VALUES (?, 'cyc-a', 'A', '1', 0, 1, 1, 0, 0)", TENANT);
        Long orgA = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_org WHERE tenant_id = ? AND code = 'cyc-a'", Long.class, TENANT);
        jdbcTemplate.update(
            "INSERT INTO sys_org (tenant_id, code, name, org_type, parent_id, level, status, sort_order, delete_flag)"
                + " VALUES (?, 'cyc-b', 'B', '1', ?, 2, 1, 0, 0)", TENANT, orgA);
        Long orgB = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_org WHERE tenant_id = ? AND code = 'cyc-b'", Long.class, TENANT);
        jdbcTemplate.update("UPDATE sys_org SET parent_id = ? WHERE id = ?", orgB, orgA);

        assertThat(sysOrgMapper.selectDescendantIdsIncludingSelf(TENANT, orgA))
            .containsExactlyInAnyOrder(orgA, orgB);
        assertThat(sysOrgMapper.selectDescendantIds(TENANT, orgA)).containsExactly(orgB);

        // —— sys_menu + subtreeHeight 深度上限（depth 列每层递增，UNION 去重无效，上限 100 截断）——
        Long[] menuIds = seedMenuCycle();
        Long menuA = menuIds[0];
        Long menuB = menuIds[1];

        assertThat(sysMenuMapper.selectDescendantIdsIncludingSelf(TENANT, menuA))
            .containsExactlyInAnyOrder(menuA, menuB);
        assertThat(sysMenuMapper.selectDescendantIds(TENANT, menuA)).containsExactly(menuB);
        assertThat(sysMenuMapper.selectSubtreeHeight(TENANT, menuA)).isEqualTo(100);

        // —— resource_entity ——
        jdbcTemplate.update(
            "INSERT INTO resource_entity (tenant_id, resource_type, code, name, status, parent_id, delete_flag)"
                + " VALUES (?, 3, 'cyc-a', 'A', 1, NULL, 0)", TENANT);
        Long resA = jdbcTemplate.queryForObject(
            "SELECT id FROM resource_entity WHERE tenant_id = ? AND code = 'cyc-a'", Long.class, TENANT);
        jdbcTemplate.update(
            "INSERT INTO resource_entity (tenant_id, resource_type, code, name, status, parent_id, delete_flag)"
                + " VALUES (?, 3, 'cyc-b', 'B', 1, ?, 0)", TENANT, resA);
        Long resB = jdbcTemplate.queryForObject(
            "SELECT id FROM resource_entity WHERE tenant_id = ? AND code = 'cyc-b'", Long.class, TENANT);
        jdbcTemplate.update("UPDATE resource_entity SET parent_id = ? WHERE id = ?", resB, resA);

        List<ResourceEntityMapper.DescendantResult> resDescendants =
            resourceEntityMapper.selectDescendantIdsBatch(TENANT, Set.of(resA));
        assertThat(resDescendants).hasSize(1);
        assertThat(resDescendants.get(0).getResourceId()).isEqualTo(resA);
        assertThat(resDescendants.get(0).getDescendantId()).isEqualTo(resB);
    }

    @Test
    @DisplayName("内存侧：组织/菜单祖先链在 2-环上返回截断链（visited 重访截断，不无限上溯）")
    void ancestorChainsTerminateOnCycle() {
        Long[] menuIds = seedMenuCycle();
        Long menuA = menuIds[0];
        Long menuB = menuIds[1];

        // 截断链语义：A → B → A（重访即停），calculateDepth = 祖先数 + 1 = 3
        assertThat(menuDomainService.getAncestorIds(TENANT, menuA)).containsExactly(menuB, menuA);
        assertThat(menuDomainService.calculateDepth(TENANT, menuA)).isEqualTo(3);

        jdbcTemplate.update(
            "INSERT INTO sys_org (tenant_id, code, name, org_type, parent_id, level, status, sort_order, delete_flag)"
                + " VALUES (?, 'cyc-a', 'A', '1', 0, 1, 1, 0, 0)", TENANT);
        Long orgA = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_org WHERE tenant_id = ? AND code = 'cyc-a'", Long.class, TENANT);
        jdbcTemplate.update(
            "INSERT INTO sys_org (tenant_id, code, name, org_type, parent_id, level, status, sort_order, delete_flag)"
                + " VALUES (?, 'cyc-b', 'B', '1', ?, 2, 1, 0, 0)", TENANT, orgA);
        Long orgB = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_org WHERE tenant_id = ? AND code = 'cyc-b'", Long.class, TENANT);
        jdbcTemplate.update("UPDATE sys_org SET parent_id = ? WHERE id = ?", orgB, orgA);

        assertThat(orgDomainService.getAncestorIds(TENANT, orgA)).containsExactly(orgB, orgA);
    }

    @Test
    @DisplayName("树写锁互斥且经事务 afterCompletion 释放（解锁不先于提交）")
    void redisLockHeldUntilTransactionCompletion() throws Exception {
        String lockKey = TreeWriteLockSupport.lockKey(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_MENU);
        org.redisson.api.RLock probeLock = redissonClient.getLock(lockKey);

        TransactionTemplate txn = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> holder = pool.submit(() -> {
                TenantContextHolder.setTenantId(TENANT);
                try {
                    txn.executeWithoutResult(status -> {
                        treeWriteLockSupport.lockTreeWrites(TENANT,
                            TreeWriteLockSupport.TreeLockTarget.SYS_MENU);
                        locked.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                } finally {
                    TenantContextHolder.clear();
                }
            });

            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

            // 持锁事务进行中（未提交）：同键互斥
            assertThat(probeLock.tryLock()).as("事务提交前同键不可获取").isFalse();

            release.countDown();
            holder.get(5, TimeUnit.SECONDS);

            // 事务结束后 afterCompletion 已释放：同键可获取（tryLock 立即返回并清理）
            assertThat(probeLock.tryLock()).as("事务结束后同键可获取").isTrue();
            probeLock.unlock();
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * T-ACCESS-166：树写锁等待有界（真实 Redis）。持锁事务未释放期间，另一事务以短等待上限取同一把锁
     * ——等待耗尽抛 LockBusyException，不释放持有者的锁；同事务重入的第二把不占等待上限；持有者
     * 事务结束后两次重入各自释放（配平），锁恢复可取。时序由闭栏确定，不依赖裸 sleep；
     * 短等待上限经手工构造的 TreeWriteLockSupport 注入，不改动上下文内的默认配置。
     */
    @Test
    @DisplayName("树写锁等待有界：持锁事务未释放时另一事务等待耗尽抛 LockBusyException，持有者的锁不受影响")
    void boundedWaitTimesOutWithoutReleasingTheHolder() throws Exception {
        TreeWriteLockSupport.TreeLockTarget target = TreeWriteLockSupport.TreeLockTarget.SYS_MENU;
        String lockKey = TreeWriteLockSupport.lockKey(TENANT, target);
        var shortWait = new LockProperties(Duration.ofMillis(200), new LockProperties.Observe(0, 0));        var impatient = new TreeWriteLockSupport(redissonClient, shortWait, lockObservation);

        TransactionTemplate txn = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> holder = pool.submit(() -> {
                TenantContextHolder.setTenantId(TENANT);
                try {
                    txn.executeWithoutResult(status -> {
                        // 同事务重入：第二次获取应立即成功，不占等待上限
                        treeWriteLockSupport.lockTreeWrites(TENANT, target);
                        treeWriteLockSupport.lockTreeWrites(TENANT, target);
                        locked.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                } finally {
                    TenantContextHolder.clear();
                }
            });
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

            // 等待方：200ms 等待上限耗尽 → LockBusyException（取得锁则返回 null 使断言失败）
            Future<LockBusyException> waiter = pool.submit(() -> {
                TenantContextHolder.setTenantId(TENANT);
                try {
                    txn.executeWithoutResult(status -> impatient.lockTreeWrites(TENANT, target));
                    return null;
                } catch (LockBusyException busy) {
                    return busy;
                } finally {
                    TenantContextHolder.clear();
                }
            });
            assertThat(waiter.get(10, TimeUnit.SECONDS))
                .as("持锁事务未释放时，等待上限耗尽必须以 LockBusyException 结束").isNotNull();

            // 等待超时不得释放持有者的锁：探测方仍取不到
            org.redisson.api.RLock probe = redissonClient.getLock(lockKey);
            assertThat(probe.tryLock()).as("等待超时后持有者的锁必须仍在").isFalse();

            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
            // 持有者事务结束（两次重入各自释放、配平）：锁完全释放，恢复可取
            assertThat(probe.tryLock()).as("持有者事务结束后锁应完全释放").isTrue();
            probe.unlock();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("主体锁等待有界：持锁事务未释放时，PG lock_timeout 触发 55P03 并转换为 LockBusyException")
    void subjectAdvisoryLockTimesOutIntoLockBusyException() throws Exception {
        var shortProps = new LockProperties(Duration.ofMillis(200), new LockProperties.Observe(0, 0));
        var shortObserve = new LockObserveSupport(shortProps, System::nanoTime);
        var impatientSubjects = new SubjectDomainServiceImpl(
            abstractUserMapper, abstractRoleMapper, null, null, null, shortObserve);

        TransactionTemplate txn = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> holder = pool.submit(() -> txn.executeWithoutResult(status -> {
                subjectDomainService.lockUserWrites(TENANT);
                locked.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

            Future<LockBusyException> waiter = pool.submit(() -> {
                try {
                    txn.executeWithoutResult(status -> impatientSubjects.lockUserWrites(TENANT));
                    return null;
                } catch (LockBusyException busy) {
                    return busy;
                }
            });
            assertThat(waiter.get(10, TimeUnit.SECONDS))
                .as("主体锁竞争超时必须抛出 LockBusyException（HTTP 409/11114）")
                .isNotNull();

            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 行为特征化用例：锁互斥由 {@link #redisLockHeldUntilTransactionCompletion} 与各写入口
     * 单测的 lockTreeWrites verify 承担确定性证明；本用例验证端到端行为——无论两请求以何种
     * 次序/交错进入，最终恒一成一败且 2-环不落库（时序完全分离时校验语义兜底，真同瞬窗口
     * 由锁兜底，两条防线共同保证该断言在锁移除前恒成立）。
     */
    @Test
    @DisplayName("交叉移动窗口：双线程同瞬 A→B 下 / B→A 下，恰好一成一败，环无法落库")
    void crossMoveCannotCreateCycle() throws Exception {
        Long aId = menuWriteAppService.createMenu(new MenuCreateReq(
            "MENU", "A", 0L, "/cycle/a", null, null, 1, null, null, null));
        Long bId = menuWriteAppService.createMenu(new MenuCreateReq(
            "MENU", "B", 0L, "/cycle/b", null, null, 1, null, null, null));

        CountDownLatch start = new CountDownLatch(1);
        Callable<Object> moveAUnderB = contextualizedMove(start, aId, bId, "a-to-b");
        Callable<Object> moveBUnderA = contextualizedMove(start, bId, aId, "b-to-a");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> f1 = pool.submit(moveAUnderB);
            Future<Object> f2 = pool.submit(moveBUnderA);
            start.countDown();
            Object r1 = f1.get(10, TimeUnit.SECONDS);
            Object r2 = f2.get(10, TimeUnit.SECONDS);

            // 无论两请求以何种次序进入锁，后进锁者校验看到先进锁者已提交的 parent → 拒绝；
            // 两个都成功即窗口未收口（旧实现交叉通过校验时的结果）
            long successes = List.of(r1, r2).stream().filter("ok"::equals).count();
            assertThat(successes).as("恰好一个移动成功（r1=%s, r2=%s）", r1, r2).isEqualTo(1);
            long rejections = List.of(r1, r2).stream()
                .filter(o -> o instanceof BizException b
                    && b.getErrorCode() == 10207)
                .count();
            assertThat(rejections).as("另一个被 MENU_PARENT_INVALID(10207) 拒绝（r1=%s, r2=%s）", r1, r2).isEqualTo(1);

            // 最终 parent 关系不构成环
            Long aParent = jdbcTemplate.queryForObject(
                "SELECT parent_id FROM sys_menu WHERE id = ?", Long.class, aId);
            Long bParent = jdbcTemplate.queryForObject(
                "SELECT parent_id FROM sys_menu WHERE id = ?", Long.class, bId);
            assertThat(aParent.equals(bId) && bParent.equals(aId))
                .as("2-环未落库").isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    /** 子线程移动任务：绑定租户/操作者上下文（ThreadLocal），异常按对象返回供断言。 */
    private Callable<Object> contextualizedMove(CountDownLatch start, Long id, Long newParent, String tag) {
        return () -> {
            TenantContextHolder.setTenantId(TENANT);
            AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
            try {
                start.await();
                menuWriteAppService.updateMenu(new MenuUpdateReq(
                    id, null, null, newParent, null, null, null, null, null, null, null));
                return "ok";
            } catch (Exception e) {
                return e;
            } finally {
                AccessRequestContext.clear();
                TenantContextHolder.clear();
            }
        };
    }

    /**
     * 删父/挂子孤儿窗口（T-ADMIN-031，Q-048）：删除方在外层事务内挂起于「hasChildren 已过、
     * 软删已写、未提交」点（锁实现下此刻持 SYS_MENU 锁），挂子方随即进场。
     * <p>
     * 有界等待分流，断言汇合后统一执行：锁实现下挂子阻塞在树写锁（2s 未完成）→ 放行删除提交、
     * 锁释放后挂子获锁重读父——父已删，10201 拒绝，无孤儿；旧实现（无锁）下挂子直通完成
     * （读父时删除未提交仍可见）→ 放行删除提交 → 存活子行指向软删父，汇合断言失败（红跑锚点）。
     * 删父后进锁的 10204 方向（挂子先提交）不在此重复——由 MenuWriteAppServiceTest
     * deleteRejectedWhenChildrenExist 锁定 hasChildren 既有拒绝行为（外评处置补）。
     * </p>
     */
    @Test
    @DisplayName("删父/挂子窗口：删除事务提交前并发挂子被锁串行化，孤儿无法落库")
    void concurrentCreateUnderDeletingParentCannotOrphan() throws Exception {
        Long parentId = menuWriteAppService.createMenu(new MenuCreateReq(
            "MENU", "待删父", 0L, "/orphan/parent", null, null, 1, null, null, null));

        TransactionTemplate txn = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch deleted = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> deleter = pool.submit(() -> {
                TenantContextHolder.setTenantId(TENANT);
                AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
                try {
                    txn.executeWithoutResult(status -> {
                        // @Transactional(REQUIRED) 加入外层事务：软删已写、hasChildren 已过、未提交
                        menuWriteAppService.deleteMenu(parentId);
                        deleted.countDown();
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                } finally {
                    AccessRequestContext.clear();
                    TenantContextHolder.clear();
                }
            });

            assertThat(deleted.await(5, TimeUnit.SECONDS))
                .as("删除方应到达挂起点（已软删未提交）").isTrue();

            java.util.concurrent.Future<Object> creator = pool.submit(() -> {
                TenantContextHolder.setTenantId(TENANT);
                AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
                try {
                    return (Object) menuWriteAppService.createMenu(new MenuCreateReq(
                        "MENU", "并发子", parentId, "/orphan/child", null, null, 1, null, null, null));
                } catch (Exception e) {
                    return e;
                } finally {
                    AccessRequestContext.clear();
                    TenantContextHolder.clear();
                }
            });

            Object result;
            try {
                // 旧实现直通毫秒级完成；锁实现下阻塞在 SYS_MENU 锁上（删除事务持锁未提交）
                result = creator.get(2, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException blockedOnLock) {
                result = null;
            }
            release.countDown();
            deleter.get(5, TimeUnit.SECONDS);
            if (result == null) {
                result = creator.get(10, TimeUnit.SECONDS);
            }

            // 汇合终态断言（两分支统一；旧实现下挂子成功+孤儿落库，本断言组失败）
            assertThat(result).as("挂子应被拒（r=%s）", result)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode
                    .MENU_NOT_FOUND.getCode());
            Long orphanChildren = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_menu WHERE tenant_id = ? AND parent_id = ? AND delete_flag = 0",
                Long.class, TENANT, parentId);
            assertThat(orphanChildren).as("不应存在指向已删父的存活子节点").isZero();
            Long parentDeleteFlag = jdbcTemplate.queryForObject(
                "SELECT delete_flag FROM sys_menu WHERE id = ?", Long.class, parentId);
            assertThat(parentDeleteFlag).as("父节点应已完成软删").isNotZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("环检测订正 SQL（runbook 同源）定位 2-环的全部环节点")
    void cycleDetectionSqlLocatesCycleNodes() {
        Long[] menuIds = seedMenuCycle();

        List<Long> cycleNodes = jdbcTemplate.queryForList(
            MENU_CYCLE_DETECTION_SQL, Long.class, TENANT);

        assertThat(cycleNodes).containsExactlyInAnyOrder(menuIds);
    }
}
