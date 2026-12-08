package cn.ac.fage.accessmesh.access.type.service.impl;

import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.OperationAppService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationImplicationDomainService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 操作目录新鲜度行为回归锁（真实 PostgreSQL + Redis + 真实 bean 链路）。
 * <p>
 * T-PERM-113 起普通判定与准入口径一致：引擎每请求从数据库批量装载新鲜操作目录
 * （含 operation_implication 蕴含边；OPERATION_PERMISSIONS_BY_TYPE 长 TTL 掩码缓存已退役），写路径
 * create/deleteOperations、add/removeImplication 提交后，新建请求按当前库定义判定——撤销覆盖边、
 * 删除覆盖操作、新增覆盖操作三场景即时翻转。该三场景行为锁首建于 T-PERM-047（当时锁 evict
 * 失效接线，旧无失效实现下红），退役后由每请求新鲜装载天然承载同一可观测行为。
 * T-ACCESS-172 起覆盖关系由蕴含边表达（原二进制位 + 继承掩码），三场景改经蕴含边写入口驱动。
 * 写走真实 OperationAppService bean；判定走真实 QueryGate（scopeAll 类型级授权 + 蕴含闭包覆盖）。
 * 三场景各用独立资源类型 + 独立操作码 + 独立主体，互不共享 EFFECTIVE_ROLES 键。
 * 另锁操作删除全引用守卫中仅此处经真实 SQL 执行的 PERM_MUTEX 引用面（授权行/蕴含边引用面随删除覆盖操作场景覆盖）。
 * </p>
 * <p>
 * Docker 不可用时由 Testcontainers 自动跳过（容器轨道，testing-standards §10）。
 * </p>
 */
class OperationPermissionFreshnessPgIT extends SharedPgItBase {

    private static final Long TENANT = 1L;

    private static final int USER_TYPE_LOCAL = 3;
    private static final int ROLE_TYPE_BASIC = 6;
    /** resource_type 种子值：DATA=4 / RESOURCE=7 / SERVICE=8 / OPERATION=12 */
    private static final String TYPE_DATA = "DATA";
    private static final String TYPE_RESOURCE = "RESOURCE";
    private static final String TYPE_SERVICE = "SERVICE";
    /** OPERATION(12) 种子操作：CREATE、MANAGE（操作者门禁；MANUAL 授权行一行一操作，两行各一） */
    private static final int TYPE_OPERATION_VALUE = 12;
    private static final String OPERATION_CREATE = "CREATE";
    private static final String OPERATION_MANAGE = "MANAGE";
    private static final int OPERATION_REFERENCED = 20069;
    private static final int OPERATION_IMPLICATION_CYCLE = 20083;

    @Autowired
    private OperationAppService operationAppService;
    @Autowired
    private OperationImplicationDomainService implicationDomainService;
    @Autowired
    private TreeWriteLockSupport treeWriteLockSupport;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private QueryGate permQueryEngine;
    @Autowired
    private JdbcTemplate jdbc;

    // ===== 种子 helper（AuthorizationChangeInvalidationPgIT 同款） =====

    private Long insertUser(Long id, String name) {
        return jdbc.queryForObject(
            "INSERT INTO abstract_user (id, tenant_id, user_type, external_id, name, enabled, extra, owner_service_code) "
                + "VALUES (?, ?, ?, ?, ?, true, '{}', NULL) RETURNING id",
            Long.class, id, TENANT, USER_TYPE_LOCAL, String.valueOf(id), name);
    }

    private Long insertRole(String externalId, String name) {
        return jdbc.queryForObject(
            "INSERT INTO abstract_role (tenant_id, role_type, external_id, name, status, extra) "
                + "VALUES (?, ?, ?, ?, 1, '{}') RETURNING id",
            Long.class, TENANT, ROLE_TYPE_BASIC, externalId, name);
    }

    private void insertUserRole(Long userId, Long roleId) {
        jdbc.update(
            "INSERT INTO user_role (tenant_id, abstract_user_id, target_type, target_id) VALUES (?, ?, 'ROLE', ?)",
            TENANT, userId, roleId);
    }

    private void insertRolePerm(Long roleId, int resourceType, String operationCode) {
        jdbc.update(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, grant_source) "
                + "VALUES (?, ?, NULL, ?, ?, true, 'MANUAL')",
            TENANT, roleId, OperationFixtures.operationId(jdbc, TENANT, resourceType, operationCode), resourceType);
    }

    /** 直插操作定义并登记其覆盖的同类型操作（蕴含边）。 */
    private long insertOperation(int resourceType, String code, String... impliedCodes) {
        return OperationFixtures.insertOperation(jdbc, TENANT, resourceType, code, impliedCodes);
    }

    private long operationId(int resourceType, String code) {
        return OperationFixtures.operationId(jdbc, TENANT, resourceType, code);
    }

    /** 操作者（OPERATION:CREATE + OPERATION:MANAGE 类型级门禁） */
    private long seedOperator(long operatorUserId) {
        Long operatorRole = insertRole("pgit47-op-role-" + operatorUserId, "T-PERM-047 操作者角色");
        insertUserRole(insertUser(operatorUserId, "T-PERM-047 操作者"), operatorRole);
        insertRolePerm(operatorRole, TYPE_OPERATION_VALUE, OPERATION_CREATE);
        insertRolePerm(operatorRole, TYPE_OPERATION_VALUE, OPERATION_MANAGE);
        return operatorUserId;
    }

    /** 受判定主体（scopeAll 类型级授权指定操作） */
    private long seedSubject(long subjectUserId, int grantType, String operationCode) {
        Long subjectRole = insertRole("pgit47-sub-role-" + subjectUserId, "T-PERM-047 受判定角色");
        insertUserRole(insertUser(subjectUserId, "T-PERM-047 受判定主体"), subjectRole);
        insertRolePerm(subjectRole, grantType, operationCode);
        return subjectUserId;
    }

    /** 以操作者身份执行真实写路径（写事务在回调返回前提交）。 */
    private void writeAs(long operatorUserId, Runnable write) {
        AccessRequestContext.bind(RequestContext.user(TENANT, operatorUserId));
        try {
            write.run();
        } finally {
            AccessRequestContext.clear();
        }
    }

    @Test
    @DisplayName("撤销覆盖关系即时生效：蕴含边移除后新建请求判定翻转（T-PERM-113 每请求新鲜装载）")
    void removeImplicationShouldFlipEngineJudgmentImmediately() {
        // DATA(4)：HELPER_A 覆盖 MAIN_A（蕴含边 HELPER_A → MAIN_A）——主体只授 HELPER_A
        insertOperation(4, "PGIT47_A_MAIN");
        insertOperation(4, "PGIT47_A_HELPER", "PGIT47_A_MAIN");
        long operator = seedOperator(940001L);
        long subject = seedSubject(940002L, 4, "PGIT47_A_HELPER");

        // 首请求装载目录（含 HELPER_A → MAIN_A 边），MAIN_A 的覆盖方含 HELPER_A 命中授位 → 放行
        assertThat(permQueryEngine.hasPermissionByCode(TENANT, subject, TYPE_DATA, null, "PGIT47_A_MAIN")).isTrue();

        // 真实写路径：撤销 HELPER_A → MAIN_A 蕴含边（HELPER_A 不再覆盖 MAIN_A）
        writeAs(operator, () -> operationAppService.removeImplication(TENANT,
            new OperationImplicationReq(TYPE_DATA, "PGIT47_A_HELPER", "PGIT47_A_MAIN"), operator));

        // 提交后新建请求按当前库装载：MAIN_A 仅被自身覆盖，HELPER_A 授权不再命中 → 拒绝。
        // 目录缓存退役前（无 evict 的 TTL 兜底形态）下陈旧目录仍算出 HELPER_A 覆盖 → 放行 → 断言失败
        assertThat(permQueryEngine.hasPermissionByCode(TENANT, subject, TYPE_DATA, null, "PGIT47_A_MAIN")).isFalse();
    }

    @Test
    @DisplayName("删除覆盖操作即时退出判定：覆盖操作删除后新建请求判定翻转（T-PERM-113 每请求新鲜装载）")
    void deleteCoveringOperationShouldFlipEngineJudgmentImmediately() {
        // RESOURCE(7)：MAIN_B 被 HELPER_B 覆盖（蕴含边 HELPER_B → MAIN_B）——主体只授 HELPER_B
        long mainOp = insertOperation(7, "PGIT47_B_MAIN");
        long helperOp = insertOperation(7, "PGIT47_B_HELPER", "PGIT47_B_MAIN");
        long operator = seedOperator(940011L);
        long subject = seedSubject(940012L, 7, "PGIT47_B_HELPER");

        // 首请求装载目录：MAIN_B 的覆盖方含 HELPER_B，命中授位 → 放行
        assertThat(permQueryEngine.hasPermissionByCode(TENANT, subject, TYPE_RESOURCE, null, "PGIT47_B_MAIN")).isTrue();

        // 操作引用守卫（20069）：主体授权行直接引用 HELPER_B → 整批拒绝
        assertThatThrownBy(() -> writeAs(operator, () -> operationAppService.deleteOperations(TENANT,
                List.of(new OperationKeyReq(TYPE_RESOURCE, "PGIT47_B_HELPER")), operator)))
            .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OPERATION_REFERENCED));

        // 裸 SQL 软删授权引用行（绕过 AOP/失效通道——保留 ROLE_PERM_SNAPSHOT 陈旧行，
        // 与操作目录共同构成「判定翻转只能来自新鲜操作定义装载」的前提）
        jdbc.update("UPDATE role_resource_permission SET delete_flag=id, deleted_at=now() "
            + "WHERE tenant_id=? AND resource_type=7 AND operation_permission_id=? AND delete_flag=0", TENANT, helperOp);

        // 引用守卫扩至蕴含边（T-ACCESS-172）：HELPER_B → MAIN_B 边仍引用 HELPER_B → 仍拒绝
        assertThatThrownBy(() -> writeAs(operator, () -> operationAppService.deleteOperations(TENANT,
                List.of(new OperationKeyReq(TYPE_RESOURCE, "PGIT47_B_HELPER")), operator)))
            .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OPERATION_REFERENCED));
        assertThat(operationId(7, "PGIT47_B_HELPER")).isEqualTo(helperOp);

        // 裸 SQL 撤边（同样绕过失效通道，前提同上）
        jdbc.update("DELETE FROM operation_implication WHERE tenant_id=? AND parent_op_id=? AND implied_op_id=?",
            TENANT, helperOp, mainOp);

        // 真实写路径：软删 HELPER_B
        writeAs(operator, () -> operationAppService.deleteOperations(TENANT,
            List.of(new OperationKeyReq(TYPE_RESOURCE, "PGIT47_B_HELPER")), operator));
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM operation_permission WHERE id=?", Long.class, helperOp))
            .isEqualTo(helperOp);

        // 提交后新建请求按当前库装载：陈旧授权快照行仍在，但目录已不含 HELPER_B 与其覆盖边——
        // HELPER_B 授权不再覆盖 MAIN_B → 拒绝。目录缓存退役前的 TTL 兜底形态下陈旧 Map 含已删行仍放行 → 断言失败
        assertThat(permQueryEngine.hasPermissionByCode(TENANT, subject, TYPE_RESOURCE, null, "PGIT47_B_MAIN")).isFalse();
    }

    @Test
    @DisplayName("操作删除全引用守卫：PERM_MUTEX 规则以候选操作为任一端点时整批拒绝，规则解除后放行（T-ACCESS-172）")
    void deleteShouldBeRejectedWhileOperationIsAnEndpointOfPermMutexRule() {
        // DATA(4)：互斥规则两端 D_MUTEX_A / D_MUTEX_B 均无授权行、接口映射、蕴含边与依赖声明
        // ——拒绝只能来自互斥规则守卫（守卫 SQL 需同时匹配 first / second 两列）
        long firstOp = insertOperation(4, "PGIT47_D_MUTEX_A");
        long secondOp = insertOperation(4, "PGIT47_D_MUTEX_B");
        jdbc.update("INSERT INTO permission_conflict_rule "
                + "(tenant_id, conflict_type, first_operation_permission_id, second_operation_permission_id) "
                + "VALUES (?, 'PERM_MUTEX', ?, ?)", TENANT, firstOp, secondOp);
        long operator = seedOperator(940031L);

        for (String code : List.of("PGIT47_D_MUTEX_A", "PGIT47_D_MUTEX_B")) {
            assertThatThrownBy(() -> writeAs(operator, () -> operationAppService.deleteOperations(TENANT,
                    List.of(new OperationKeyReq(TYPE_DATA, code)), operator)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(OPERATION_REFERENCED);
                    assertThat(e.getMessage()).contains("PERM_MUTEX rules=");
                });
        }

        // 裸 SQL 软删互斥规则后引用解除，真实写路径放行（两操作均软删）
        jdbc.update("UPDATE permission_conflict_rule SET delete_flag=id, deleted_at=now() "
            + "WHERE tenant_id=? AND first_operation_permission_id=?", TENANT, firstOp);
        writeAs(operator, () -> operationAppService.deleteOperations(TENANT,
            List.of(new OperationKeyReq(TYPE_DATA, "PGIT47_D_MUTEX_A"),
                     new OperationKeyReq(TYPE_DATA, "PGIT47_D_MUTEX_B")), operator));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM operation_permission "
                + "WHERE tenant_id=? AND id IN (?, ?) AND delete_flag = id", Long.class, TENANT, firstOp, secondOp))
            .isEqualTo(2L);
    }

    @Test
    @DisplayName("新增覆盖关系即时生效：登记蕴含边后新操作参与覆盖判定（T-PERM-113 每请求新鲜装载）")
    void addImplicationShouldFlipEngineJudgmentImmediately() {
        // SERVICE(8)：仅 MAIN_C；真实写路径新增 HELPER_C（尚不覆盖任何操作），主体授 HELPER_C
        insertOperation(8, "PGIT47_C_MAIN");
        long operator = seedOperator(940021L);
        writeAs(operator, () -> operationAppService.createOperation(TENANT, TYPE_SERVICE, "PGIT47_C_HELPER", "新增覆盖操作", operator));
        long subject = seedSubject(940022L, 8, "PGIT47_C_HELPER");

        // 首请求装载目录（无 HELPER_C → MAIN_C 边），MAIN_C 的覆盖方不含授位 → 拒绝
        assertThat(permQueryEngine.hasPermissionByCode(TENANT, subject, TYPE_SERVICE, null, "PGIT47_C_MAIN")).isFalse();

        // 真实写路径：登记 HELPER_C → MAIN_C 蕴含边——HELPER_C 开始覆盖 MAIN_C
        writeAs(operator, () -> operationAppService.addImplication(TENANT,
            new OperationImplicationReq(TYPE_SERVICE, "PGIT47_C_HELPER", "PGIT47_C_MAIN"), operator));

        // 提交后新建请求按当前库装载：MAIN_C 的覆盖方含 HELPER_C，命中授位 → 放行。
        // 目录缓存退役前的 TTL 兜底形态下陈旧 Map 缺该边 → 仍拒绝 → 断言失败
        assertThat(permQueryEngine.hasPermissionByCode(TENANT, subject, TYPE_SERVICE, null, "PGIT47_C_MAIN")).isTrue();
    }

    @Test
    @DisplayName("并发追加互指蕴含边：RESOURCE_ENTITY 锁串行 + flushCache 绕开锁前 MyBatis 一级缓存，后到方必报 20083 零成环（T-ACCESS-172）")
    void concurrentMutualImplicationShouldBeSerializedAndBypassStaleSessionCache() throws Exception {
        long opAId = insertOperation(4, "PGIT47_CONC_A");
        long opBId = insertOperation(4, "PGIT47_CONC_B");
        OperationPermission opA = opEntity(opAId, 4, "PGIT47_CONC_A");
        OperationPermission opB = opEntity(opBId, 4, "PGIT47_CONC_B");
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        CountDownLatch t1LockedAndInserted = new CountDownLatch(1);
        CountDownLatch releaseT1Commit = new CountDownLatch(1);
        CountDownLatch t2PrimedCacheBeforeLock = new CountDownLatch(1);
        AtomicReference<Thread> t2Thread = new AtomicReference<>();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Void> f1 = pool.submit(() -> {
                tx.executeWithoutResult(status -> {
                    treeWriteLockSupport.lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
                    implicationDomainService.addImplication(TENANT, opA, opB, 940041L);
                    t1LockedAndInserted.countDown();
                    try {
                        assertThat(releaseT1Commit.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                });
                return null;
            });

            assertThat(t1LockedAndInserted.await(10, TimeUnit.SECONDS)).isTrue();

            Future<Throwable> f2 = pool.submit(() -> {
                t2Thread.set(Thread.currentThread());
                try {
                    tx.executeWithoutResult(status -> {
                        // 故意在取锁前先执行同一条 Mapper 查询，把锁前空边集写入 MyBatis 会话一级缓存；
                        // 若 OperationImplicationMapper.selectByTenantAndResourceTypes 缺 flushCache="true"，
                        // 锁后重读会命中旧缓存并放过二元环 B → A
                        assertThat(implicationDomainService.selectByResourceTypes(TENANT, Set.of(4)))
                            .noneMatch(e -> opAId == e.getParentOpId() && opBId == e.getImpliedOpId());
                        t2PrimedCacheBeforeLock.countDown();
                        treeWriteLockSupport.lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
                        implicationDomainService.addImplication(TENANT, opB, opA, 940042L);
                    });
                    return null;
                } catch (Throwable error) {
                    return error;
                }
            });

            assertThat(t2PrimedCacheBeforeLock.await(10, TimeUnit.SECONDS)).isTrue();
            // 确定性等待线程 2 进入锁等待（不依赖裸 sleep 余量）
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline && !f2.isDone()) {
                Thread worker = t2Thread.get();
                if (worker != null && (worker.getState() == Thread.State.WAITING
                    || worker.getState() == Thread.State.TIMED_WAITING)) {
                    break;
                }
                Thread.onSpinWait();
            }
            assertThat(f2.isDone()).as("线程 1 未提交释放锁前，线程 2 必须阻塞在 RESOURCE_ENTITY 锁上").isFalse();

            releaseT1Commit.countDown();
            f1.get(10, TimeUnit.SECONDS);
            Throwable t2Error = f2.get(10, TimeUnit.SECONDS);

            assertThat(t2Error)
                .as("线程 2 锁后须绕开一级缓存读到 A → B 并按 20083 成环拒绝")
                .isInstanceOfSatisfying(BizException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(OPERATION_IMPLICATION_CYCLE));
            assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM operation_implication WHERE tenant_id=? AND resource_type=4 "
                    + "AND ((parent_op_id=? AND implied_op_id=?) OR (parent_op_id=? AND implied_op_id=?))",
                Long.class, TENANT, opAId, opBId, opBId, opAId)).isEqualTo(1L);
        } finally {
            releaseT1Commit.countDown();
            pool.shutdownNow();
        }
    }

    private static OperationPermission opEntity(long id, int resourceType, String code) {
        OperationPermission op = new OperationPermission();
        op.setId(id);
        op.setTenantId(TENANT);
        op.setResourceType(resourceType);
        op.setCode(code);
        op.setName(code);
        return op;
    }
}
