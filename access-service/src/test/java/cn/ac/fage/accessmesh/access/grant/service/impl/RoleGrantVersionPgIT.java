package cn.ac.fage.accessmesh.access.grant.service.impl;

import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.dto.req.RolePermissionListReq;
import cn.ac.fage.accessmesh.access.grant.service.PermissionGrantAppService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.resource.service.PermissionManifestAppService;
import cn.ac.fage.accessmesh.access.resource.service.ResourceEntitySyncAppService;
import cn.ac.fage.accessmesh.access.resource.service.ResourceManageAppService;
import cn.ac.fage.accessmesh.access.resource.service.ServiceConfigAppService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.Dependency;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.ResourceKey;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.Requirement;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntityFullSyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncItem;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncScope;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceKeyReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * 角色授权版本（T-ACCESS-171，重构方案 §6.1；契约 §11.2/§11.4）：真实 PG 上的版本表语义与
 * apply-grant-plan 乐观并发控制端到端验收——陈旧版本的提交被明确拒绝且计划一行不落；
 * 删除级联与自动授权重算同事务递增版本；授权读取的条目与版本取自同一快照；统一资源删除入口
 * （重构方案 §5.1）在同步删除、全量漂移删除与服务删除三条通道上回收授权行并递增版本。
 * <p>
 * 需要在读取链路的语句间隙注入并发提交，故对版本领域服务挂 spy，使用独立 Spring 上下文。
 * </p>
 */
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
class RoleGrantVersionPgIT {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 7, 0, 0);
    private static int nextType = 2100;

    /** 快照用例的并发注入只触发一次：并发线程自身收尾读版本时不得再次触发。 */
    private final AtomicBoolean interleaved = new AtomicBoolean();

    private record Fixture(String source, String code, int type) {}

    private record Role(long id, String externalId) {}

    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) { ItInfra.register(registry, RoleGrantVersionPgIT.class); }
    @Autowired private PermissionGrantAppService grants;
    @Autowired private PermissionManifestAppService manifests;
    @Autowired private ResourceEntitySyncAppService resources;
    @Autowired private ResourceManageAppService resourceManage;
    @Autowired private ServiceConfigAppService serviceConfigs;
    @MockitoSpyBean private RoleGrantVersionDomainService versions;
    @MockitoSpyBean private QueryGate engine;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach void allowManagement() {
        doReturn(true).when(engine).hasPermissionByCode(anyLong(), any(), anyString(), any(), anyString());
        doReturn(java.util.Set.of()).when(engine).getDeniedEntityIds(any(), any(), any(), any(), any());
        doReturn(java.util.Set.of()).when(engine).getDeniedResourceCodes(any(), any(), any(), any(), any());
        jdbc.execute("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) SELECT 1,6,'bootstrap-admin','admin' WHERE NOT EXISTS (SELECT 1 FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0)");
    }
    @AfterEach void clear() { AccessRequestContext.clear(); }

    // ========== 版本表语义 ==========

    @Test void absentRecordReadsAsZeroAndEachVersionIsConsumedOnlyOnce() {
        Role role = newRole();
        assertThat(currentVersion(role)).isZero();

        versions.incrementIfCurrent(1L, role.id(), 0L);
        assertThat(currentVersion(role)).isEqualTo(1L);
        // 同一期望版本只能成功一次：再按 0 提交即并发冲突，版本原地不动
        assertThatThrownBy(() -> versions.incrementIfCurrent(1L, role.id(), 0L))
            .isInstanceOf(BizException.class)
            .extracting("errorCode").isEqualTo(AccessErrorCode.GRANT_VERSION_CONFLICT.getCode());
        assertThat(currentVersion(role)).isEqualTo(1L);

        versions.incrementIfCurrent(1L, role.id(), 1L);
        assertThat(currentVersion(role)).isEqualTo(2L);
    }

    @Test void batchIncrementCreatesMissingRowsAndAdvancesExistingRows() {
        Role fresh = newRole();
        Role seasoned = newRole();
        for (long expected = 0; expected < 3; expected++) {
            versions.incrementIfCurrent(1L, seasoned.id(), expected);
        }

        versions.incrementAll(1L, Set.of(fresh.id(), seasoned.id()));

        // 无记录的角色以 1 写入，已有记录加 1
        assertThat(currentVersion(fresh)).isEqualTo(1L);
        assertThat(currentVersion(seasoned)).isEqualTo(4L);
        // 版本按 (tenant_id, abstract_role_id) 隔离
        assertThat(versions.currentVersion(2L, fresh.id())).isZero();
        // 空集合零写入
        int rows = jdbc.queryForObject("SELECT count(*) FROM role_grant_version WHERE tenant_id=1", Integer.class);
        versions.incrementAll(1L, Set.of());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_grant_version WHERE tenant_id=1", Integer.class)).isEqualTo(rows);
    }

    // ========== apply-grant-plan 乐观并发控制 ==========

    @Test void staleApplyIsRejectedWithoutPersistingItsPlan() {
        Fixture f = fixture();
        Role role = newRole();
        long seenByBoth = currentVersion(role);
        assertThat(seenByBoth).isZero();

        RolePermissionItemsResp first = grant(f, role, "a", "VIEW", seenByBoth);
        assertThat(first.grantVersion()).isEqualTo(1L);
        assertThat(first.items()).hasSize(1);

        // 两位管理员打开的是同一版本的授权页：后提交者被明确拒绝，计划中的授权行一行不落
        assertThatThrownBy(() -> grant(f, role, "b", "VIEW", seenByBoth))
            .isInstanceOf(BizException.class)
            .extracting("errorCode").isEqualTo(AccessErrorCode.GRANT_VERSION_CONFLICT.getCode());
        assertThat(currentVersion(role)).isEqualTo(1L);
        assertThat(facts(role)).containsExactly("a:VIEW");

        // 按最新版本重新提交即成功
        RolePermissionItemsResp retried = grant(f, role, "b", "VIEW", currentVersion(role));
        assertThat(retried.grantVersion()).isEqualTo(2L);
        assertThat(facts(role)).containsExactlyInAnyOrder("a:VIEW", "b:VIEW");
    }

    @Test void autoDepChangeOutsideApplyPlanBumpsVersionWhileNoDiffRecomputeDoesNot() {
        Fixture f = fixture();
        Role role = newRole();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        // 同一事务两处变更：授权计划的条件递增 + 物化出 b:READ 的重算递增
        grant(f, role, "a", "VIEW", currentVersion(role));
        assertThat(currentVersion(role)).isEqualTo(2L);

        // c 无出边：授权计划照常递增一次，重算无 diff 不重复递增
        grant(f, role, "c", "VIEW", currentVersion(role));
        assertThat(currentVersion(role)).isEqualTo(3L);

        // 同步通道删除资源 b 不经 apply-grant-plan：AUTO_DEP 行收缩时版本同事务前进
        assertThat(single(f, "DELETE", "b", 2, 1).applied()).isTrue();
        assertThat(currentVersion(role)).isEqualTo(4L);
        assertThat(facts(role)).containsExactlyInAnyOrder("a:VIEW", "c:VIEW");
    }

    @Test void resourceDeletionBumpsOnlyRolesWhoseGrantsWereRemoved() {
        Fixture f = managedFixture();
        Role holder = newRole();
        Role bystander = newRole();
        grant(f, holder, "a", "VIEW", currentVersion(holder));
        grant(f, bystander, "b", "VIEW", currentVersion(bystander));

        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        resourceManage.deleteResources(1L, List.of(new ResourceKeyReq(f.code(), "a", null)), 100L);

        assertThat(currentVersion(holder)).isEqualTo(2L);
        assertThat(currentVersion(bystander)).isEqualTo(1L);

        // 幂等重放：资源已删，没有授权行被移除，不再产生版本变更
        resourceManage.deleteResources(1L, List.of(new ResourceKeyReq(f.code(), "a", null)), 100L);
        assertThat(currentVersion(holder)).isEqualTo(2L);
    }

    @Test void listReadsItemsAndGrantVersionFromOneSnapshot() throws Exception {
        Fixture f = fixture();
        Role role = newRole();
        grant(f, role, "a", "VIEW", currentVersion(role));

        // 条目已读、版本未读的间隙里，另一管理员提交了一次授权变更
        doAnswer(call -> {
            if (interleaved.compareAndSet(false, true)) {
                try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
                    pool.submit(() -> {
                        AccessRequestContext.bind(RequestContext.user(1L, 100L));
                        try {
                            long latest = jdbc.queryForObject(
                                "SELECT grant_version FROM role_grant_version WHERE tenant_id=1 AND abstract_role_id=?",
                                Long.class, role.id());
                            grants.applyGrantPlan(1L, plan(f, role, "b", "VIEW", latest));
                        } finally {
                            AccessRequestContext.clear();
                        }
                    }).get(30, TimeUnit.SECONDS);
                }
            }
            return call.callRealMethod();
        }).when(versions).currentVersion(1L, role.id());

        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        RolePermissionItemsResp resp = grants.listPermissions(1L,
            new RolePermissionListReq(null, "BASIC_ROLE", role.externalId(), null, null));

        // 「旧条目 + 新版本」会让授权页带着最新版本提交基于旧条目的编辑，静默覆写刚提交的变更
        assertThat(resp.items()).hasSize(1);
        assertThat(resp.grantVersion()).isEqualTo(1L);
        assertThat(currentVersion(role)).isEqualTo(2L);
    }

    // ========== 统一资源删除入口（重构方案 §5.1）：任一通道删除同一资源产生同一业务结果 ==========

    @Test void syncDeleteRecyclesGrantsOnTheDeletedResourceTogetherWithChildPermissions() {
        Fixture f = fixture();
        Role role = newRole();
        grant(f, role, "a", "VIEW", currentVersion(role));
        long childGrant = insertChildGrant(f, role, "d", "a");

        assertThat(single(f, "DELETE", "a", 2, 1).applied()).isTrue();

        // 指向被删资源的主授权与其 depend_on 子权限（挂在另一资源 d 上）一并回收；d 自身保留
        assertThat(validGrantIds(role)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM role_resource_permission WHERE id=?", Long.class, childGrant))
            .isNotZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id=1 AND resource_type=? AND code='d' AND delete_flag=0",
            Integer.class, f.type())).isEqualTo(1);
        assertThat(currentVersion(role)).isEqualTo(2L);
    }

    @Test void fullSyncDriftDeletionRecyclesGrantsOnMissingResourcesOnly() {
        Fixture f = fixture();
        Role missing = newRole();
        Role kept = newRole();
        grant(f, missing, "a", "VIEW", currentVersion(missing));
        grant(f, kept, "c", "VIEW", currentVersion(kept));
        AccessRequestContext.bind(RequestContext.service(1L, f.source()));
        var retained = List.of(new ResourceEntitySyncItem("c", null, "c", null, null, null, null, 1, null, null, null,
            new SyncVersionRef(AT.plusDays(1), 2L)));

        SyncResultResp resp = resources.fullSync(1L, new ResourceEntityFullSyncReq(
            new ResourceEntitySyncScope(f.source(), f.code()), retained, "2"), null);

        // a/b/d 三个缺失项被差异校准删除
        assertThat(resp.detail().deactivatedCount()).isEqualTo(3);
        assertThat(validGrantIds(missing)).isEmpty();
        assertThat(currentVersion(missing)).isEqualTo(2L);
        // 保留资源上的授权不受影响
        assertThat(facts(kept)).containsExactly("c:VIEW");
        assertThat(currentVersion(kept)).isEqualTo(1L);
    }

    @Test void serviceDeletionClearsDependencyFootprintAndRecomputesAutoDep() {
        Fixture f = fixture();
        Role role = newRole();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grant(f, role, "a", "VIEW", currentVersion(role));
        assertThat(autoDepFacts(role)).containsExactly("b:READ");
        long serviceId = jdbc.queryForObject(
            "SELECT id FROM service_config WHERE tenant_id=1 AND service_code=? AND delete_flag=0", Long.class, f.source());

        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        serviceConfigs.deleteServiceConfigsByIds(1L, List.of(serviceId), 100L);

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM permission_dependency_declaration WHERE tenant_id=1 AND source_service=? AND delete_flag=0",
            Integer.class, f.source())).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_dependency WHERE tenant_id=1 AND owner_service_code=? AND delete_flag=0",
            Integer.class, f.source())).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM service_manifest_sync WHERE tenant_id=1 AND source_service=? AND delete_flag=0",
            Integer.class, f.source())).isZero();
        // 依赖边随服务消亡：由 a:VIEW 推导出的 b:READ 自动授权同事务回收，显式授权保留
        assertThat(autoDepFacts(role)).isEmpty();
        assertThat(facts(role)).containsExactly("a:VIEW");
    }

    /** 按 apply-grant-plan 的落库形状直插一条 depend_on 子权限（挂在另一资源上，随主授权一并回收）。 */
    private long insertChildGrant(Fixture f, Role role, String childResourceCode, String parentResourceCode) {
        long parent = jdbc.queryForObject("""
                SELECT p.id FROM role_resource_permission p JOIN resource_entity r ON r.id = p.resource_entity_id
                WHERE p.tenant_id=1 AND p.abstract_role_id=? AND r.resource_type=? AND r.code=? AND p.delete_flag=0
                """, Long.class, role.id(), f.type(), parentResourceCode);
        return jdbc.queryForObject("""
                INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,
                    depend_on,scope_all,can_grant,grant_source)
                SELECT 1,?,r.id,r.resource_type,
                    (SELECT op.id FROM operation_permission op
                     WHERE op.tenant_id=1 AND op.resource_type=r.resource_type AND op.code='READ' AND op.delete_flag=0),
                    ?,false,false,'MANUAL' FROM resource_entity r
                WHERE r.tenant_id=1 AND r.resource_type=? AND r.code=? AND r.delete_flag=0
                RETURNING id
                """, Long.class, role.id(), parent, f.type(), childResourceCode);
    }

    private List<Long> validGrantIds(Role role) {
        return jdbc.queryForList(
            "SELECT id FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? AND delete_flag=0",
            Long.class, role.id());
    }

    private List<String> autoDepFacts(Role role) {
        return jdbc.queryForList("""
                SELECT r.code || ':' || op.code
                FROM role_resource_permission p
                JOIN resource_entity r ON r.id = p.resource_entity_id
                JOIN operation_permission op ON op.id = p.operation_permission_id
                WHERE p.tenant_id=1 AND p.abstract_role_id=? AND p.delete_flag=0 AND p.grant_source='AUTO_DEP' ORDER BY r.code
                """, String.class, role.id());
    }

    // ========== 夹具与辅助 ==========

    /** SYNC 托管的业务类型与经全量同步落入的 a/b/c/d 资源（同步通道入口只对 SYNC 托管类型开放）。 */
    private Fixture fixture() {
        int type = nextType++;
        String code = "GV_" + type;
        String source = "grantver-" + UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'grantver')", source);
        insertType(type, code, "SYNC", source);
        Fixture f = new Fixture(source, code, type);
        AccessRequestContext.bind(RequestContext.service(1L, source));
        var items = List.of("a", "b", "c", "d").stream()
            .map(c -> new ResourceEntitySyncItem(c, null, c, null, null, null, null, 1, null, null, null, new SyncVersionRef(AT, 1L))).toList();
        assertThat(resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(source, code), items, "1"), null)
            .detail().appliedCount()).isEqualTo(4);
        return f;
    }

    /** IAM 管理员维护的业务类型与直插的 a/b 资源（管理面删除只对非 SYNC 托管类型开放）。 */
    private Fixture managedFixture() {
        int type = nextType++;
        String code = "GVM_" + type;
        insertType(type, code, "MANAGED", null);
        for (String c : List.of("a", "b")) {
            jdbc.update("INSERT INTO resource_entity(tenant_id,resource_type,code,code_type,name) VALUES(1,?,?,'default',?)", type, c, c);
        }
        return new Fixture(null, code, type);
    }

    private void insertType(int type, String code, String mode, String source) {
        jdbc.update("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name,managed_mode,sync_source_service) VALUES(1,'resource_type',?,?,'grantver',?,?)",
            code, type, mode, source);
        OperationFixtures.insertOperation(jdbc, 1L, type, "VIEW");
        OperationFixtures.insertOperation(jdbc, 1L, type, "READ");
        // 操作者（bootstrap-admin）对该类型的类型级 canGrant 覆盖行：100L 绑定 bootstrap-admin，
        // 使 checkCanGrant 真实装载操作者授权事实（引擎真实查询）
        long operatorRoleId = jdbc.queryForObject("SELECT id FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0", Long.class);
        jdbc.update("INSERT INTO user_role(tenant_id,abstract_user_id,target_type,target_id) VALUES (1,100,'ROLE',?) ON CONFLICT DO NOTHING", operatorRoleId);
        for (String operationCode : List.of("VIEW", "READ")) {
            jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,NULL,?,?,true,true,'MANUAL')",
                operatorRoleId, type, OperationFixtures.operationId(jdbc, 1L, type, operationCode));
        }
    }

    private Role newRole() {
        String externalId = "gv-role-" + UUID.randomUUID();
        long id = jdbc.queryForObject("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) VALUES(1,(SELECT type_value FROM type_definition WHERE tenant_id=1 AND type_key='role_type' AND type_code='BASIC_ROLE'),?,'gv role') RETURNING id",
            Long.class, externalId);
        return new Role(id, externalId);
    }

    private Dependency dep(Fixture f, String key, String from, String to, String trigger, String required) {
        return new Dependency(key, new ResourceKey(f.code(), from, null), List.of(trigger),
            List.of(new Requirement(new ResourceKey(f.code(), to, null), List.of(required))), null);
    }

    private void publish(Fixture f, Dependency... dependencies) {
        AccessRequestContext.bind(RequestContext.service(1L, f.source()));
        assertThat(manifests.fullSync(1L, new PermissionManifestReq(1, "1", "original", List.of(dependencies)))
            .detail().failedCount()).isZero();
    }

    private SyncResultResp single(Fixture f, String action, String code, int generation, int status) {
        AccessRequestContext.bind(RequestContext.service(1L, f.source()));
        return resources.sync(1L, new ResourceEntitySyncReq(action, f.code(), code, null, code, null, null, null, null,
            status, null, f.source(), null, null, new SyncVersionRef(AT, (long) generation), Integer.toString(generation)), null);
    }

    private ApplyGrantPlanReq plan(Fixture f, Role role, String resourceCode, String operationCode, long expectedGrantVersion) {
        return new ApplyGrantPlanReq(null, "BASIC_ROLE", role.externalId(), expectedGrantVersion,
            new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                new ApplyGrantPlanReq.GrantRecordKey(f.code(), resourceCode, "default", operationCode,
                    ScopeMode.INSTANCE, null, null, null), null, null)), null, null));
    }

    private RolePermissionItemsResp grant(Fixture f, Role role, String resourceCode, String operationCode, long expectedGrantVersion) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        return grants.applyGrantPlan(1L, plan(f, role, resourceCode, operationCode, expectedGrantVersion));
    }

    private long currentVersion(Role role) { return versions.currentVersion(1L, role.id()); }

    private List<String> facts(Role role) {
        return jdbc.queryForList("""
                SELECT r.code || ':' || op.code
                FROM role_resource_permission p
                JOIN resource_entity r ON r.id = p.resource_entity_id
                JOIN operation_permission op ON op.id = p.operation_permission_id
                WHERE p.tenant_id=1 AND p.abstract_role_id=? AND p.delete_flag=0
                  AND COALESCE(p.grant_source,'MANUAL')='MANUAL' ORDER BY r.code
                """, String.class, role.id());
    }
}
