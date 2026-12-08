package cn.ac.fage.accessmesh.access.resource.service.impl;

import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncItem;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntityFullSyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncScope;

import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.resource.service.PermissionManifestAppService;
import cn.ac.fage.accessmesh.access.resource.service.ResourceEntitySyncAppService;
import cn.ac.fage.accessmesh.access.sync.dto.*;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationUpdateReq;
import cn.ac.fage.accessmesh.access.type.dto.req.TypeUpdateReq;
import cn.ac.fage.accessmesh.access.type.service.OperationAppService;
import cn.ac.fage.accessmesh.access.type.service.TypeDefinitionAppService;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;

/** 真实写入口的声明生命周期；管理门禁放行，编译/锁/事务/SQL 均使用真实组件。 */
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
class DependencyLifecyclePgIT {
    private static final LocalDateTime AT = LocalDateTime.of(2026,9,21,0,0);
    private static int nextType = 1600;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) { ItInfra.register(registry, DependencyLifecyclePgIT.class); }
    @Autowired private PermissionManifestAppService manifests;
    @Autowired private ResourceEntitySyncAppService resources;
    @Autowired private OperationAppService operations;
    @Autowired private TypeDefinitionAppService types;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoSpyBean private TreeWriteLockSupport locks;
    @MockitoBean private QueryGate engine;
    @BeforeEach void allowManagement() {
        when(engine.hasPermissionByCode(anyLong(), any(), anyString(), any(), anyString())).thenReturn(true);
        jdbc.execute("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) SELECT 1,6,'bootstrap-admin','admin' WHERE NOT EXISTS (SELECT 1 FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0)");
    }
    @AfterEach void clear() { AccessRequestContext.clear(); }

    @Test void shouldWithdrawBothSidesOfDeletedMiddle_thenRecoverOnlyByOriginalManifestReplay() {
        Fixture f = fixture();
        publish(f);
        assertThat(single(f,"DELETE","b",2,1).applied()).isTrue();
        assertThat(edges(f)).isZero();
        assertThat(rejected(f)).isEqualTo(2);
        assertThat(dirty(f)).isTrue();
        assertThat(single(f,"UPSERT","b",3,2).applied()).isTrue();
        assertThat(edges(f)).isZero();
        assertThat(rejected(f)).isEqualTo(2);
        assertThat(publish(f).detail().failedCount()).isZero();
        assertThat(edges(f)).isEqualTo(2);
        assertThat(dirty(f)).isFalse();
    }

    @Test void shouldKeepGraphIdentityOnDisableAndEnable() {
        Fixture f = fixture(); publish(f);
        var ids = jdbc.queryForList("SELECT id FROM resource_dependency WHERE owner_service_code=? AND delete_flag=0 ORDER BY id", Long.class, f.source());
        assertThat(single(f,"DISABLE","b",2,0).applied()).isTrue();
        assertThat(single(f,"UPSERT","b",3,1).applied()).isTrue();
        operations.updateOperation(1L,new OperationUpdateReq(f.code(),"VIEW","renamed"),100L);
        assertThat(jdbc.queryForList("SELECT id FROM resource_dependency WHERE owner_service_code=? AND delete_flag=0 ORDER BY id", Long.class, f.source())).isEqualTo(ids);
        assertThat(dirty(f)).isFalse();
    }

    @Test void shouldClearFullScopeContributionsAndPreserveOtherService() {
        Fixture f = fixture(); Fixture other = fixture(); publish(f); publish(other);
        bind(f);
        assertThat(resources.fullSync(1L,new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(),f.code()),List.of(),"2"),null).detail().deactivatedCount()).isEqualTo(3);
        assertThat(edges(f)).isZero(); assertThat(rejected(f)).isEqualTo(2);
        assertThat(edges(other)).isEqualTo(2); assertThat(dirty(other)).isFalse();
    }

    @Test void shouldRollbackResourceVersionAndGraph_whenLifecycleWriteFails() {
        Fixture f = fixture(); publish(f);
        jdbc.execute("""
                CREATE FUNCTION reject_dependency_dirty() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN IF NEW.is_dirty THEN RAISE EXCEPTION 'injected dirty failure'; END IF; RETURN NEW; END $$;
                CREATE TRIGGER reject_dependency_dirty BEFORE UPDATE ON service_manifest_sync
                FOR EACH ROW EXECUTE FUNCTION reject_dependency_dirty();
                """);
        try {
            assertThatThrownBy(() -> single(f,"DELETE","b",2,1)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(edges(f)).isEqualTo(2); assertThat(rejected(f)).isZero(); assertThat(dirty(f)).isFalse();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM resource_entity WHERE resource_type=? AND code='b' AND delete_flag=0",Integer.class,f.type())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT max_generation FROM resource_publication_state WHERE source_service=?",Long.class,f.source())).isEqualTo(1);
        } finally { jdbc.execute("DROP TRIGGER reject_dependency_dirty ON service_manifest_sync; DROP FUNCTION reject_dependency_dirty()"); }
        assertThat(single(f,"DELETE","b",2,1).applied()).isTrue();
        assertThat(edges(f)).isZero();
    }

    @Test void shouldRejectOperationRemovalWhileDeclarationsReferenceIt_andKeepRejectionsUntilSourceRepublishes() {
        Fixture f = fixture(); publish(f);
        long viewId = OperationFixtures.operationId(jdbc, 1L, f.type(), "VIEW");
        var edgeIds = jdbc.queryForList("SELECT id FROM resource_dependency WHERE owner_service_code=? AND delete_flag=0 ORDER BY id", Long.class, f.source());
        assertThat(edgeIds).hasSize(2);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        // T-ACCESS-172：操作以 ID 为身份、无位值变更面——依赖声明与编译边引用的操作不可删除，整批拒绝且零副作用
        assertThatThrownBy(() -> operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L))
            .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getErrorCode()).isEqualTo(20069));
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM operation_permission WHERE id=?", Long.class, viewId)).isZero();
        assertThat(jdbc.queryForList("SELECT id FROM resource_dependency WHERE owner_service_code=? AND delete_flag=0 ORDER BY id", Long.class, f.source())).isEqualTo(edgeIds);
        assertThat(rejected(f)).isZero();
        assertThat(dirty(f)).isFalse();
        // 声明撤回（清单清空）后引用清空，删除放行
        assertThat(withdraw(f).applied()).isTrue();
        assertThat(edges(f)).isZero();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L);
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM operation_permission WHERE id=?", Long.class, viewId)).isEqualTo(viewId);
        // 操作缺席后源服务重发原声明：REJECTED / OPERATION_INVALID（真库拒绝原因）；补建同名操作不自愈，须源服务重发
        assertThat(republish(f, "3").detail().failedCount()).isEqualTo(2);
        assertThat(rejected(f)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT reject_reason FROM permission_dependency_declaration WHERE source_service=? AND delete_flag=0", String.class, f.source())).containsOnly("OPERATION_INVALID");
        assertThat(edges(f)).isZero();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.createOperation(1L, f.code(), "VIEW", "view", 100L);
        assertThat(rejected(f)).isEqualTo(2);
        assertThat(republish(f, "4").detail().failedCount()).isZero();
        assertThat(edges(f)).isEqualTo(2);
    }

    @Test void shouldRejectOperationRemovalWhileRejectedDeclarationsStillNameIt_byTriggerOrByRequiredOperation() {
        Fixture f = fixture();
        // ab 以 VIEW 触发（声明原文的触发操作）；bc 不限定触发操作、要求目标 VIEW（声明原文的目标操作）
        bind(f);
        manifests.fullSync(1L,new PermissionManifestReq(1,"1","original",List.of(dependency(f,"ab","a","b"),
                new Dependency("bc",new ResourceKey(f.code(),"b",null),List.of(),
                        List.of(new Requirement(new ResourceKey(f.code(),"c",null),List.of("VIEW"))),null))));
        assertThat(edges(f)).isEqualTo(2);
        long viewId = OperationFixtures.operationId(jdbc, 1L, f.type(), "VIEW");
        // 中间资源删除使两条声明降级：行上不再有解析后的操作 ID（列为 NULL / 空数组），声明原文仍点名 VIEW
        assertThat(single(f,"DELETE","b",2,1).applied()).isTrue();
        assertThat(edges(f)).isZero();
        assertThat(rejected(f)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM permission_dependency_declaration WHERE source_service=? AND delete_flag=0 "
                + "AND compile_status='REJECTED' AND source_operation_id IS NULL AND required_operation_ids = '[]'::jsonb",
                Integer.class, f.source())).isEqualTo(2);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        // 守卫对降级声明按原文操作码匹配：操作仍被已发布声明点名，删除整批拒绝且零副作用
        assertThatThrownBy(() -> operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20069);
                assertThat(e.getMessage()).contains("dependency declarations=");
            });
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM operation_permission WHERE id=?", Long.class, viewId)).isZero();
        assertThat(rejected(f)).isEqualTo(2);
        // 声明撤回后引用清空，删除放行
        assertThat(withdraw(f).applied()).isTrue();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L);
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM operation_permission WHERE id=?", Long.class, viewId)).isEqualTo(viewId);
    }

    @Test void shouldRetireTypeDeclarations_andMarkOwnerChangeDirtyWithoutResolvingRejected() {
        Fixture f = fixture(); publish(f); bind(f);
        resources.fullSync(1L,new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(),f.code()),List.of(),"2"),null);
        assertThat(publish(f).detail().failedCount()).isEqualTo(2);
        assertThat(dirty(f)).isFalse();
        String owner="changed-"+UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'new owner')",owner);
        types.updateType(1L,new TypeUpdateReq(f.typeId(),null,null,null,null,null,null,"SYNC",owner,null,null,null,null,null),100L);
        assertThat(dirty(f)).isTrue(); assertThat(rejected(f)).isEqualTo(2); assertThat(edges(f)).isZero();
        types.deleteTypesByIds(1L,List.of(f.typeId()),100L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM permission_dependency_declaration WHERE source_service=? AND delete_flag=0",Integer.class,f.source())).isZero();
    }

    @Test void shouldCompileAfterConcurrentResourceDeletionCommits() throws Exception {
        Fixture f = fixture(); publish(f);
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch manifestAtLock = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        doAnswer(call -> {
            if (Thread.currentThread().getName().equals("lifecycle-manifest-waiter")) manifestAtLock.countDown();
            return call.callRealMethod();
        }).when(locks).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var deletion = pool.submit(() -> new TransactionTemplate(transactions).execute(status -> {
                bind(f);
                try {
                    assertThat(single(f,"DELETE","b",2,1).applied()).isTrue();
                    changed.countDown(); await(commit); return true;
                } finally { AccessRequestContext.clear(); }
            }));
            try {
                await(changed);
                var replay = pool.submit(() -> {
                    Thread.currentThread().setName("lifecycle-manifest-waiter");
                    try { return publish(f); } finally { AccessRequestContext.clear(); }
                });
                await(manifestAtLock); commit.countDown();
                assertThat(deletion.get(20,TimeUnit.SECONDS)).isTrue();
                var response = replay.get(20,TimeUnit.SECONDS);
                assertThat(response.detail().failedCount()).isEqualTo(2);
                assertThat(response.detail().itemResults()).allSatisfy(item ->
                        assertThat(item.reason()).isEqualTo("RESOURCE_MISSING"));
                assertThat(edges(f)).isZero();
            } finally { commit.countDown(); }
        }
    }

    private static void await(CountDownLatch latch) {
        try { assertThat(latch.await(20,TimeUnit.SECONDS)).as("lifecycle transaction gate reached").isTrue(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    private cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp publish(Fixture f) {
        bind(f); return manifests.fullSync(1L,new PermissionManifestReq(1,"1","original",List.of(dependency(f,"ab","a","b"),dependency(f,"bc","b","c"))));
    }
    /** 撤回该服务全部声明（清单清空，代次 2）。 */
    private cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp withdraw(Fixture f) {
        bind(f); return manifests.fullSync(1L,new PermissionManifestReq(1,"2","withdraw",List.of()));
    }
    /** 以指定代次重发原始声明（REJECTED 行仅由源服务重发恢复）。 */
    private cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp republish(Fixture f,String generation) {
        bind(f); return manifests.fullSync(1L,new PermissionManifestReq(1,generation,"republish-"+generation,
                List.of(dependency(f,"ab","a","b"),dependency(f,"bc","b","c"))));
    }
    private Dependency dependency(Fixture f,String key,String from,String to) {
        return new Dependency(key,new ResourceKey(f.code(),from,null),List.of("VIEW"),List.of(new Requirement(new ResourceKey(f.code(),to,null),List.of("VIEW"))),null);
    }
    private cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp single(Fixture f,String action,String code,int generation,int status) {
        bind(f);return resources.sync(1L,new ResourceEntitySyncReq(action,f.code(),code,null,code,null,null,null,null,status,null,f.source(),null,null,new SyncVersionRef(AT,(long)generation),Integer.toString(generation)),null);
    }
    private int edges(Fixture f) { return jdbc.queryForObject("SELECT count(*) FROM resource_dependency WHERE owner_service_code=? AND delete_flag=0",Integer.class,f.source()); }
    private int rejected(Fixture f) { return jdbc.queryForObject("SELECT count(*) FROM permission_dependency_declaration WHERE source_service=? AND delete_flag=0 AND compile_status='REJECTED'",Integer.class,f.source()); }
    private boolean dirty(Fixture f) { return jdbc.queryForObject("SELECT is_dirty FROM service_manifest_sync WHERE source_service=?",Boolean.class,f.source()); }
    private void bind(Fixture f) { AccessRequestContext.bind(RequestContext.service(1L,f.source())); }
    private Fixture fixture() {
        int type=nextType++; String code="LIFECYCLE_"+type; String source="lifecycle-"+UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'lifecycle')",source);
        long id=jdbc.queryForObject("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name,managed_mode,sync_source_service) VALUES(1,'resource_type',?,?,'lifecycle','SYNC',?) RETURNING id",Long.class,code,type,source);
        OperationFixtures.insertOperation(jdbc, 1L, type, "VIEW");
        var f=new Fixture(source,code,type,id);bind(f);
        var items=List.of("a","b","c").stream().map(c->new ResourceEntitySyncItem(c,null,c,null,null,null,null,1,null,null,null,new SyncVersionRef(AT,1L))).toList();
        assertThat(resources.fullSync(1L,new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(source,code),items,"1"),null).detail().appliedCount()).isEqualTo(3);
        return f;
    }
    private record Fixture(String source,String code,int type,long typeId) {}
}
