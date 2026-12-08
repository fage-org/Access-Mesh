package cn.ac.fage.accessmesh.access.type.service.impl;

import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.type.service.TypeDefinitionAppService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/** 混合类型删除与现役组织/角色投影锁顺序的确定性交错，真实事务及 Redis 锁。 */
@Tag("testcontainers")
@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
        "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
        "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.nacos.config.import-check.enabled=false",
        "spring.cloud.nacos.discovery.enabled=false"
})
class MixedTypeDeletionLockPgIT {
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, MixedTypeDeletionLockPgIT.class);
    }

    @Autowired private TypeDefinitionAppService service;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoSpyBean private TreeWriteLockSupport locks;
    @MockitoBean private QueryGate gate;
    @Autowired private cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper types;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1, 2})
    void lockProtectedTypeReadsMustObserveAnotherCommittedTransaction(int lookup) {
        String code = "FRESH_TYPE_" + lookup;
        long id = insertType("resource_type", code, 930 + lookup);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            java.util.function.Supplier<cn.ac.fage.accessmesh.access.type.entity.TypeDefinition> read =
                () -> switch (lookup) {
                    case 0 -> types.selectValidById(1L, id);
                    case 1 -> types.selectByTypeKeyAndCode(1L, "resource_type", code);
                    default -> types.selectValidByIds(1L, Set.of(id)).getFirst();
                };
            assertThat(read.get().getName()).isEqualTo(code);
            java.util.concurrent.CompletableFuture.runAsync(() -> jdbc.update(
                "UPDATE type_definition SET name='committed-new-name' WHERE id=?", id)).join();
            locks.lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
            assertThat(read.get().getName()).isEqualTo("committed-new-name");
        });
    }

    @Test
    void shouldAcquireRoleBeforeResource_whenRoleProjectionTransactionIsInFlight() throws Exception {
        when(gate.getDeniedResourceCodes(anyLong(), anyLong(), any(), any(), any())).thenReturn(Set.of());
        long resourceType = insertType("resource_type", "LOCK_RESOURCE", 920);
        long roleType = insertType("role_type", "LOCK_ROLE", 921);
        CountDownLatch roleHeld = new CountDownLatch(1);
        CountDownLatch deletionAtFirstLock = new CountDownLatch(1);
        CountDownLatch continueProjection = new CountDownLatch(1);
        AtomicBoolean takeResource = new AtomicBoolean(false);
        AtomicReference<TreeWriteLockSupport.TreeLockTarget> firstDeletionLock = new AtomicReference<>();
        doAnswer(invocation -> {
            if (Thread.currentThread().getName().equals("mixed-type-deletion")) {
                firstDeletionLock.compareAndSet(null, invocation.getArgument(1));
                deletionAtFirstLock.countDown();
            }
            return invocation.callRealMethod();
        }).when(locks).lockTreeWrites(anyLong(), any());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var projection = pool.submit(() -> new TransactionTemplate(transactions).execute(status -> {
                locks.lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
                roleHeld.countDown();
                await(continueProjection);
                // 镜像 OrgWriteAppServiceImpl 的既有先角色、后资源顺序。
                if (takeResource.get()) {
                    locks.lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
                }
                return true;
            }));
            try {
                await(roleHeld);
                var deletion = pool.submit(() -> {
                    Thread.currentThread().setName("mixed-type-deletion");
                    service.deleteTypesByIds(1L, List.of(resourceType, roleType), 100L);
                });
                await(deletionAtFirstLock);
                // 旧反序在此稳定失败；finally 释放角色事务，避免故意制造不可退出的真实死锁。
                assertThat(firstDeletionLock.get()).isEqualTo(TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
                takeResource.set(true);
                continueProjection.countDown();
                assertThat(projection.get(20, TimeUnit.SECONDS)).isTrue();
                deletion.get(20, TimeUnit.SECONDS);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM type_definition WHERE id IN (?,?) AND delete_flag<>0",
                        Integer.class, resourceType, roleType)).isEqualTo(2);
            } finally {
                continueProjection.countDown();
            }
        }
    }

    @Test
    void pureUserTypeDeletionMustWaitForInFlightAuthorizationWrite() throws Exception {
        // T-ACCESS-171：纯 user_type 删除的授权级联（授权行软删与角色授权版本递增）隶属 RESOURCE_ENTITY
        // 锁域，与授权写入口互斥。旧实现（不取该锁）下删除线程不会走到取锁处，取锁闸门等待失败，本用例必红
        when(gate.getDeniedResourceCodes(anyLong(), anyLong(), any(), any(), any())).thenReturn(Set.of());
        long userType = insertType("user_type", "LOCK_PURE_USER_TYPE", 923);
        CountDownLatch resourceHeld = new CountDownLatch(1);
        CountDownLatch deletionAtLock = new CountDownLatch(1);
        CountDownLatch continueAuthorization = new CountDownLatch(1);
        AtomicBoolean deletionPassedLock = new AtomicBoolean(false);
        doAnswer(invocation -> {
            if (Thread.currentThread().getName().equals("pure-type-deletion")) {
                deletionAtLock.countDown();
                Object acquired = invocation.callRealMethod();
                deletionPassedLock.set(true);
                return acquired;
            }
            return invocation.callRealMethod();
        }).when(locks).lockTreeWrites(anyLong(), any());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var authorization = pool.submit(() -> new TransactionTemplate(transactions).execute(status -> {
                // 镜像授权写入口：apply-grant-plan 在 RESOURCE_ENTITY 锁内完成授权行写入与版本递增
                locks.lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
                resourceHeld.countDown();
                await(continueAuthorization);
                return true;
            }));
            try {
                await(resourceHeld);
                var deletion = pool.submit(() -> {
                    Thread.currentThread().setName("pure-type-deletion");
                    service.deleteTypesByIds(1L, List.of(userType), 100L);
                });
                await(deletionAtLock);
                // 授权写事务仍持锁：删除停在真实取锁处，尚未越过锁、类型行未软删
                assertThat(deletionPassedLock).isFalse();
                assertThat(deletion.isDone()).isFalse();
                assertThat(jdbc.queryForObject("SELECT delete_flag FROM type_definition WHERE id = ?",
                        Long.class, userType)).isZero();
                continueAuthorization.countDown();
                assertThat(authorization.get(20, TimeUnit.SECONDS)).isTrue();
                deletion.get(20, TimeUnit.SECONDS);
                // 持锁事务结束后删除继续并完成
                assertThat(deletionPassedLock).isTrue();
                assertThat(jdbc.queryForObject("SELECT delete_flag FROM type_definition WHERE id = ?",
                        Long.class, userType)).isNotZero();
            } finally {
                continueAuthorization.countDown();
            }
        }
    }

    private long insertType(String key, String code, int value) {
        return jdbc.queryForObject("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name) VALUES (1,?,?,?,?) RETURNING id",
                Long.class, key, code, value, code);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).as("lock entry gate reached").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("lock gate interrupted", e);
        }
    }
}
