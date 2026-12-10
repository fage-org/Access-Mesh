package cn.ac.fage.accessmesh.access.grant.service.impl;

import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.service.PermissionGrantAppService;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.resource.service.PermissionManifestAppService;
import cn.ac.fage.accessmesh.access.resource.service.ResourceEntitySyncAppService;
import cn.ac.fage.accessmesh.access.role.service.RoleManageAppService;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntityFullSyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncItem;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncScope;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.service.OperationAppService;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.Dependency;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.ResourceKey;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.Requirement;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

/**
 * T-PERM-072 自动授权物化与共享推导验收（真实 PG/Redis + 真实写入口链路）。
 * <p>
 * 覆盖设计 §6.3.1 全部可检验预期与 §7 触发面：apply-grant-plan 授/撤触发完整重算、
 * 共享来源单源保留/末源回收、条件变体（含 NULL）直传、AUTO/MANUAL 并存、中间事实传播、
 * 资源停用暂停传播/启停重建（重构方案 §5.3）、manifest 撤依赖收缩、操作生命周期引用拒绝（20069）、
 * 角色删除级联回收（拍板 A），以及 M4 提交闸门（新种子未提交时删边）。
 * 引擎对候选行的消费语义由 AutoGrantEngineContractPgIT（078）校准，本类断言物化事实行。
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
class AutoGrantMaterializationPgIT {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 9, 21, 0, 0);
    private static int nextType = 1900;
    private static int nextRoleType;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) { ItInfra.register(registry, AutoGrantMaterializationPgIT.class); }
    @Autowired private PermissionGrantAppService grants;
    @Autowired private PermissionManifestAppService manifests;
    @Autowired private ResourceEntitySyncAppService resources;
    @Autowired private OperationAppService operations;
    @Autowired private cn.ac.fage.accessmesh.access.type.service.TypeDefinitionAppService types;
    @Autowired private cn.ac.fage.accessmesh.access.role.service.AbstractRoleSyncAppService roleSync;
    @Autowired private RoleManageAppService roleManage;
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private TreeWriteLockSupport locks;
    @MockitoSpyBean private QueryGate engine;
    @Autowired private cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService grantVersionTypeResolution;
    @Autowired private cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    @BeforeEach void allowManagement() {
        doReturn(true).when(engine).hasPermissionByCode(anyLong(), any(), anyString(), any(), anyString());
        doReturn(java.util.Set.of()).when(engine).getDeniedResourceCodes(any(), any(), any(), any(), any());
        jdbc.execute("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) SELECT 1,6,'bootstrap-admin','admin' WHERE NOT EXISTS (SELECT 1 FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0)");
    }
    @AfterEach void clear() { AccessRequestContext.clear(); }

    // ========== 授权种子生命周期 → 物化与收缩 ==========

    @Test void shouldMaterializeFromManualSeedAndShrinkWhenSeedRemoved() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        assertThat(autoRow(f, "b", "READ")).satisfies(row -> {
            assertThat(row.get("can_grant")).isEqualTo(false);
            assertThat(row.get("depend_on")).isNull();
            assertThat(row.get("scope_all")).isEqualTo(false);
            assertThat(row.get("grant_source")).isEqualTo("AUTO_DEP");
        });
        revoke(f, manualPermId(f, "a", "VIEW"));
        assertThat(autoFacts(f)).isEmpty();
    }

    @Test void shouldKeepInlineConditionVariantAlongsideNullVariantAndVanishWithItsSeed() {
        // MANUAL 种子单形态（manual_direct 唯一）——NULL 与带内联条件变体经两个种子源并存：
        // a:VIEW（内联条件）与 c:VIEW 无条件共享边到 b，推导出 b:READ 两个条件变体；
        // 派生行复制种子的内联表达式/哈希/可下发位，按规范化哈希与 NULL 变体去重并存
        Fixture f = fixture();
        long conditionsBefore = conditionRows();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "cb", "c", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", inline("inline-a"));
        String hash = inlineHashOf(f, "inline-a");
        assertThat(autoFacts(f)).containsExactly("b:READ#" + hash);
        assertThat(autoRow(f, "b", "READ"))
            .containsEntry("condition_id", null)
            .containsEntry("inline_condition", "resource.code != \"inline-a\"")
            .containsEntry("inline_condition_hash", sha256("resource.code != \"inline-a\""))
            .containsEntry("inline_gateway_evaluable", Boolean.FALSE);
        grantTo(f, "c", "VIEW", null);
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ#" + hash, "b:READ");
        // 撤无条件种子：仅移除 NULL 变体；带内联条件的变体保留（多来源按事实键独立存续）
        revoke(f, manualPermId(f, "c", "VIEW", null));
        assertThat(autoFacts(f)).containsExactly("b:READ#" + hash);
        assertThat(inlineGrantCount(f)).isEqualTo(2);
        // 撤带内联条件的种子：自动变体随 desired 消失；内联条件随授权行消亡，条件表自始至终不变
        revoke(f, manualPermId(f, "a", "VIEW", hash));
        assertThat(autoFacts(f)).isEmpty();
        assertThat(inlineGrantCount(f)).isZero();
        assertThat(conditionRows()).isEqualTo(conditionsBefore);
    }

    @Test void shouldKeepDownstreamWhenSharedSourceRemains_thenWithdrawOnLastSource() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "cb", "c", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        grantTo(f, "c", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        revoke(f, manualPermId(f, "a", "VIEW"));
        assertThat(autoFacts(f)).containsExactly("b:READ");
        revoke(f, manualPermId(f, "c", "VIEW"));
        assertThat(autoFacts(f)).isEmpty();
    }

    @Test void shouldKeepAutoDepAlongsideIndependentManualGrant() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        grantTo(f, "b", "READ", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        assertThat(manualFacts(f)).containsExactly("a:VIEW", "b:READ");
        revoke(f, manualPermId(f, "a", "VIEW"));
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).containsExactly("b:READ");
    }

    @Test void shouldPropagateThroughIntermediateFactsAndWithdrawWholeChain() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");
        revoke(f, manualPermId(f, "a", "VIEW"));
        assertThat(autoFacts(f)).isEmpty();
    }

    @Test void shouldNotBorrowUnconditionalVariantFromUntriggeredOperation() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "EXPORT", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).isEmpty();
        grantTo(f, "a", "EXPORT", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
    }

    // ========== §7 触发面 ==========

    @Test void shouldPausePropagationOnDisable_andRebuildOnRestore() {
        // 重构方案 §5.3：停用资源暂停作为 AUTO_DEP 传播节点——种子不穿过它、它也不接收推导事实
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");

        // 停用中间节点 b：种子不沿 b 的出边传播，b:READ 与 c:VIEW 同事务回收；MANUAL 种子保留
        assertThat(single(f, "DISABLE", "b", 2, 0).applied()).isTrue();
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
        // 恢复 b：此刻角色在 b 上已没有授权行，须经上游 a 的持有角色定位并重建推导
        assertThat(single(f, "UPSERT", "b", 3, 1).applied()).isTrue();
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");

        // 停用目标 c：暂停节点不接收推导事实；恢复后重建
        assertThat(single(f, "DISABLE", "c", 4, 0).applied()).isTrue();
        assertThat(autoFacts(f)).containsExactly("b:READ");
        assertThat(single(f, "UPSERT", "c", 5, 1).applied()).isTrue();
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");

        // 停用种子资源 a：其上的种子不沿出边传播；恢复后重建
        assertThat(single(f, "DISABLE", "a", 6, 0).applied()).isTrue();
        assertThat(autoFacts(f)).isEmpty();
        assertThat(single(f, "UPSERT", "a", 7, 1).applied()).isTrue();
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");

        // FULL 清单携带 status 同样触发：整批应用完后统一重算
        assertThat(fullSyncWithStatus(f, 8, "a", 0).detail().failedCount()).isZero();
        assertThat(resourceStatus(f, "a")).isZero();
        assertThat(autoFacts(f)).isEmpty();
        assertThat(fullSyncWithStatus(f, 9, "a", 1).detail().failedCount()).isZero();
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");
    }

    @Test void shouldKeepUnrelatedPaths_whileAnIntermediateResourceIsDisabled() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"),
            dep(f, "dc", "d", "c", "VIEW", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");

        assertThat(single(f, "DISABLE", "b", 2, 0).applied()).isTrue();
        assertThat(autoFacts(f)).isEmpty();
        // 停用期间新增的合法种子仍按图推导：d → c 不经过暂停节点 b
        grantTo(f, "d", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("c:VIEW");
        // 恢复 b：a 的链路重建，d 的独立路径保留且不重复
        assertThat(single(f, "UPSERT", "b", 3, 1).applied()).isTrue();
        assertThat(autoFacts(f)).containsExactly("b:READ", "c:VIEW");
    }

    @Test void shouldShrinkAutoDepOnResourceDelete_withoutExtraManifest() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactlyInAnyOrder("b:READ", "c:VIEW");
        assertThat(single(f, "DELETE", "b", 2, 1).applied()).isTrue();
        assertThat(autoFacts(f)).isEmpty();
        // MANUAL 种子行现状滞留（fail-close 语义，072 只收缩自动结果）
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
    }

    @Test void shouldShrinkAutoDepWhenManifestWithdrawsDependency() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        publishEmpty(f, 2);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
    }

    @Test void shouldRejectOperationLifecycleWhileReferenced_thenAllowAfterWithdraw() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        // T-PERM-072 操作生命周期守卫（设计 §7）：操作被有效授权行引用（角色种子 + 操作者覆盖行）时
        // 整批拒绝、零副作用；操作以 ID 为身份，不存在「位值变更」面
        assertThatThrownBy(() -> operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
            .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.OPERATION_REFERENCED.getCode());
        assertThat(autoFacts(f)).containsExactly("b:READ");
        // 清掉授权行引用后，依赖声明仍以 VIEW 作触发操作（T-ACCESS-172：声明与编译图同样构成引用）
        softDeleteGrantRows(f, "VIEW");
        assertThatThrownBy(() -> operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
            .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.OPERATION_REFERENCED.getCode());
        // 全部引用撤回（授权行已清 + 清单撤回依赖声明）后删除放行
        publishEmpty(f, 2);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L);
        assertThat(autoFacts(f)).isEmpty();
    }

    @Test void shouldRemoveAllGrantRowsOnRoleDeletion() {
        // 角色删除：带内联条件的种子行与派生行一并软删（内联条件随行消亡），条件表不变
        Fixture f = fixture();
        long conditionsBefore = conditionRows();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", inline("inline-role"));
        assertThat(autoFacts(f)).containsExactly("b:READ#" + inlineHashOf(f, "inline-role"));
        roleManage.deleteRoles(1L, List.of(f.roleId()), 100L);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).isEmpty();
        assertThat(conditionRows()).isEqualTo(conditionsBefore);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE abstract_role_id=? AND delete_flag=0",
            Integer.class, f.roleId())).isZero();
    }

    @Test void shouldShrinkAutoDepOnFullSyncMissingDeletion() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        // FULL 缺失删除：清单保留 a/c/d（版本递增），b 漂移删除——自动授权同事务收缩
        bind(f);
        var kept = List.of("a", "c", "d").stream()
            .map(c -> new ResourceEntitySyncItem(c, null, c, null, null, null, null, 1, null, null, null, new SyncVersionRef(AT, 2L))).toList();
        assertThat(resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(), f.code()), kept, "2"), null)
            .detail().deactivatedCount()).isEqualTo(1);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
    }

    @Test void shouldRecomputeWhenImplicationEdgeChangesTriggerCoverage() {
        // 覆盖关系变更触发面（T-ACCESS-172）：补登记 VIEW → EXPORT 蕴含边后，既有种子 a:VIEW
        // 覆盖触发操作 EXPORT——物化链同事务即时生效；且不重编译声明、不重建编译边、不置 manifest is_dirty
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "EXPORT", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).isEmpty();
        List<Long> compiledEdgeIdsBefore = jdbc.queryForList(
            "SELECT id FROM resource_dependency WHERE tenant_id=1 AND owner_service_code=? AND delete_flag=0 ORDER BY id",
            Long.class, f.source());
        assertThat(compiledEdgeIdsBefore).hasSize(1);
        assertThat(jdbc.queryForObject(
            "SELECT is_dirty FROM service_manifest_sync WHERE tenant_id=1 AND source_service=? AND delete_flag=0",
            Boolean.class, f.source())).isFalse();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.addImplication(1L, new OperationImplicationReq(f.code(), "VIEW", "EXPORT"), 100L);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        assertThat(jdbc.queryForList(
            "SELECT id FROM resource_dependency WHERE tenant_id=1 AND owner_service_code=? AND delete_flag=0 ORDER BY id",
            Long.class, f.source())).containsExactlyElementsOf(compiledEdgeIdsBefore);
        assertThat(jdbc.queryForObject(
            "SELECT is_dirty FROM service_manifest_sync WHERE tenant_id=1 AND source_service=? AND delete_flag=0",
            Boolean.class, f.source())).isFalse();
        // 撤销覆盖边：触发不再满足，按覆盖关系推导出的事实同事务收缩，同样不重建编译边、不置 is_dirty
        operations.removeImplication(1L, new OperationImplicationReq(f.code(), "VIEW", "EXPORT"), 100L);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(jdbc.queryForList(
            "SELECT id FROM resource_dependency WHERE tenant_id=1 AND owner_service_code=? AND delete_flag=0 ORDER BY id",
            Long.class, f.source())).containsExactlyElementsOf(compiledEdgeIdsBefore);
        assertThat(jdbc.queryForObject(
            "SELECT is_dirty FROM service_manifest_sync WHERE tenant_id=1 AND source_service=? AND delete_flag=0",
            Boolean.class, f.source())).isFalse();
    }

    @Test void shouldRejectOwnershipChangeWhileResourcesExist_andRetireTypeAfterClearing() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        long typeId = jdbc.queryForObject("SELECT id FROM type_definition WHERE tenant_id=1 AND type_value=?", Long.class, f.type());
        String newOwner = "owner-" + UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'new owner')", newOwner);
        cn.ac.fage.accessmesh.access.type.dto.req.TypeUpdateReq update = new cn.ac.fage.accessmesh.access.type.dto.req.TypeUpdateReq(
            typeId, null, null, null, null, null, null, "SYNC", newOwner, null, null, null, null, null);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        // T-PERM-052 20056：类型下有有效资源行时所有权声明不可变更（变更面资源在时不可达）
        assertThatThrownBy(() -> types.updateType(1L, update, 100L))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .hasMessageContaining("不可变更");
        // 合法完整空清单清空资源：AUTO_DEP 同事务收缩（验收「含合法完整空清单」）；指向已删资源的
        // MANUAL 种子随统一资源删除入口一并回收（T-ACCESS-171，原「MANUAL 种子滞留到类型删除」缺口收口）
        bind(f);
        assertThat(resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(), f.code()), List.of(), "2"), null)
            .detail().deactivatedCount()).isEqualTo(4);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).isEmpty();
        // 资源清空后所有权变更放行；类型删除收尾清理该类型下全部残留（授权根等类型级行）
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        types.updateType(1L, update, 100L);
        types.deleteTypesByIds(1L, List.of(typeId), 100L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id=1 AND resource_type=? AND delete_flag=0",
            Integer.class, f.type())).isZero();
    }

    @Test void shouldRecycleAuthorityRootOnOwnerRoleDeletion() {
        // 拍板 A 特性面：角色删除级联回收其 AUTHORITY_ROOT 行。T-PERM-099 起经指针引用的
        // 真实所有者删除被引用守卫拒绝（20073），本用例的 fixture 角色无指针指向（externalId
        // 随机、种子行为直插）——锁的是「非指针来源/守卫前遗留残留种子行」的回收机制（契约
        // §13.1：该回路面仅剩残留行随角色删除可达）
        Fixture f = fixture();
        String ownerExternal = "ag-owner-" + UUID.randomUUID();
        long ownerRoleId = jdbc.queryForObject("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) VALUES (1,6,?,'ag owner role') RETURNING id", Long.class, ownerExternal);
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,condition_id,depend_on,grant_source) "
            + "VALUES (1,?,NULL,?,?,true,true,NULL,NULL,'AUTHORITY_ROOT')", ownerRoleId, f.type(), operationId(f, "VIEW"));
        roleManage.deleteRoles(1L, List.of(ownerRoleId), 100L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE abstract_role_id=? AND grant_source='AUTHORITY_ROOT' AND delete_flag=0",
            Integer.class, ownerRoleId)).isZero();
    }

    @Test void shouldRollbackSeedAndAutoDepTogether_whenAutoDepWriteFails() {
        // §7/§16 事务中断回滚：同事务先写入的种子行随 AUTO_DEP 行写入失败一并回滚（无半物化状态）
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        jdbc.execute("""
                CREATE FUNCTION reject_auto_dep_write() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN IF NEW.grant_source = 'AUTO_DEP' THEN RAISE EXCEPTION 'injected auto-dep failure'; END IF; RETURN NEW; END $$;
                CREATE TRIGGER reject_auto_dep_write BEFORE INSERT ON role_resource_permission
                FOR EACH ROW EXECUTE FUNCTION reject_auto_dep_write();
                """);
        try {
            assertThatThrownBy(() -> grantTo(f, "a", "VIEW", null))
                .hasMessageContaining("injected auto-dep failure");
        } finally {
            jdbc.execute("DROP TRIGGER reject_auto_dep_write ON role_resource_permission; DROP FUNCTION reject_auto_dep_write()");
        }
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).isEmpty();
        // 回滚后重放同请求成功（无半切换状态残留）
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
    }

    @Test void shouldRecycleGrantsOnRoleSyncDeleteChannel_andNotLockOperationGuard() {
        // 外评 P2-1 通道接线：角色同步 DELETE 同事务回收授权行（拍板 A 同款）；回收后死角色
        // 不参与物化重建、不构成 20069 引用。角色同步只接受自定义类型（T-PERM-124），
        // 夹具角色改用测试内建的自定义角色类型，保留本通道的行为锁
        String roleTypeCode = insertCustomRoleType();
        Fixture f = fixture(roleTypeCode);
        // fixture 服务声明该自定义类型的同步白名单（service_config.extra.syncTypes）
        jdbc.update("UPDATE service_config SET extra=CAST(? AS jsonb) WHERE tenant_id=1 AND service_code=?",
                "{\"syncTypes\":{\"roleTypeCodes\":[\"" + roleTypeCode + "\"]}}", f.source());
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        bind(f);
        roleSync.sync(1L, new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncReq(
            "DELETE", roleTypeCode, f.roleExternal(), null, null, null, f.roleExternal(), null, null, null,
            f.source(), null, null, new SyncVersionRef(AT, 1L)), null);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).isEmpty();
        // 已删角色不再构成操作引用；清操作者覆盖行（有效角色的合法引用）并撤回依赖声明后 VIEW 删除放行
        softDeleteGrantRows(f, "VIEW");
        publishEmpty(f, 2);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE abstract_role_id=? AND delete_flag=0",
                Integer.class, f.roleId())).isZero();
    }

    @Test void shouldRejectRoleSyncOnPresetRoleType_andKeepManagementPlaneRole() {
        // T-PERM-124：角色同步只接受自定义类型——服务把 BASIC_ROLE 写进白名单，也不能经同步删除
        // 管理面创建的功能角色：入口 20022，角色与其 MANUAL/AUTO_DEP 授权行原样保留
        Fixture f = fixture();
        jdbc.update("UPDATE service_config SET extra=CAST('{\"syncTypes\":{\"roleTypeCodes\":[\"BASIC_ROLE\"]}}' AS jsonb) WHERE tenant_id=1 AND service_code=?", f.source());
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        bind(f);
        assertThatThrownBy(() -> roleSync.sync(1L, new cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncReq(
                "DELETE", "BASIC_ROLE", f.roleExternal(), null, null, null, f.roleExternal(), null, null, null,
                f.source(), null, null, new SyncVersionRef(AT, 1L)), null))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ROLE_TYPE_MISMATCH.getCode());
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
        assertThat(autoFacts(f)).containsExactly("b:READ");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM abstract_role WHERE id=? AND delete_flag=0",
                Integer.class, f.roleId())).isEqualTo(1);
    }

    @Test void shouldNotRebuildAutoDepForDeletedRoleOnRecomputeDefense() {
        // 外评 P2-1 防御层：任意通道/DB 直写留下的已删角色授权行，重算不重建 AUTO_DEP、
        // 20069 守卫不被死角色引用锁死
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        assertThat(autoFacts(f)).containsExactly("b:READ");
        // 裸 SQL 软删角色行（模拟未接线通道/历史脏数据），授权行滞留
        jdbc.update("UPDATE abstract_role SET delete_flag=id, deleted_at=now() WHERE id=?", f.roleId());
        assertThat(autoFacts(f)).isNotEmpty();
        // manifest 撤依赖触发受影响角色重算：死角色种子被过滤（不重建），其 AUTO_DEP 按
        // desired 恒空整体回收；滞留 MANUAL 行不由物化删除（现状语义）且不构成 20069 引用
        publishEmpty(f, 2);
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
        softDeleteGrantRows(f, "VIEW");
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        operations.deleteOperations(1L, List.of(new OperationKeyReq(f.code(), "VIEW")), 100L);
    }

    // ========== M4 提交闸门：新种子未提交时删边 ==========

    @Test void shouldWithdrawAutoDepWhenEdgeDeletedAfterUncommittedSeedCommits() throws Exception {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        CountDownLatch grantAtLock = new CountDownLatch(1);
        CountDownLatch withdrawSubmitted = new CountDownLatch(1);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            // 会合点=已获得锁（callRealMethod 返回后），确保删边线程在锁上排队而非先行获锁
            if ("auto-grant-grant-waiter".equals(Thread.currentThread().getName())) grantAtLock.countDown();
            return result;
        }).when(locks).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            var grantFuture = CompletableFuture.supplyAsync(() -> {
                Thread.currentThread().setName("auto-grant-grant-waiter");
                try {
                    grantTo(f, "a", "VIEW", null);
                    return true;
                } finally { AccessRequestContext.clear(); }
            }, pool);
            assertThat(grantAtLock.await(20, TimeUnit.SECONDS)).as("grant thread reached resource lock").isTrue();
            // 删边事务在锁上排队（授予事务未提交前不可进入）
            var withdrawFuture = CompletableFuture.supplyAsync(() -> {
                try { publishEmpty(f, 2); return true; } finally { AccessRequestContext.clear(); }
            }, pool);
            withdrawSubmitted.countDown();
            assertThat(grantFuture.get(30, TimeUnit.SECONDS)).isTrue();
            assertThat(withdrawFuture.get(30, TimeUnit.SECONDS)).isTrue();
        }
        // 授予先提交（旧图物化 b:READ），删边随后获锁提交并重算 → 无来源自动行被回收
        assertThat(autoFacts(f)).isEmpty();
        assertThat(manualFacts(f)).containsExactly("a:VIEW");
    }

    // ========== 夹具与辅助 ==========

    private record Fixture(String source, String code, int type, String roleTypeCode, long roleId, String roleExternal) {}

    private Fixture fixture() { return fixture("BASIC_ROLE"); }

    /** roleTypeCode：夹具角色所属角色类型（预置 BASIC_ROLE，或 {@link #insertCustomRoleType} 建的自定义类型）。 */
    private Fixture fixture(String roleTypeCode) {
        int type = nextType++;
        String code = "AG_" + type;
        String source = "autogrant-" + UUID.randomUUID();
        String roleExternal = "ag-role-" + UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'autogrant')", source);
        jdbc.update("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name,managed_mode,sync_source_service) VALUES(1,'resource_type',?,?,'autogrant','SYNC',?)",
            code, type, source);
        OperationFixtures.insertOperation(jdbc, 1L, type, "VIEW");
        OperationFixtures.insertOperation(jdbc, 1L, type, "READ");
        OperationFixtures.insertOperation(jdbc, 1L, type, "EXPORT");
        long roleId = jdbc.queryForObject("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) VALUES(1,(SELECT type_value FROM type_definition WHERE tenant_id=1 AND type_key='role_type' AND type_code=?),?,'ag role') RETURNING id",
                Long.class, roleTypeCode, roleExternal);
        // 操作者（bootstrap-admin）类型级 canGrant 覆盖行：单 canonical 操作各一行（MANUAL 行一操作）；
        // 100L 绑定 bootstrap-admin 使 checkCanGrant 真实装载操作者授权事实（引擎真实查询）
        long operatorRoleId = jdbc.queryForObject("SELECT id FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0", Long.class);
        jdbc.update("INSERT INTO user_role(tenant_id,abstract_user_id,target_type,target_id) VALUES (1,100,'ROLE',?) ON CONFLICT DO NOTHING", operatorRoleId);
        for (String operationCode : List.of("VIEW", "READ", "EXPORT")) {
            jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,NULL,?,?,true,true,'MANUAL')",
                operatorRoleId, type, OperationFixtures.operationId(jdbc, 1L, type, operationCode));
        }
        Fixture f = new Fixture(source, code, type, roleTypeCode, roleId, roleExternal);
        bind(f);
        var items = List.of("a", "b", "c", "d").stream()
            .map(c -> new ResourceEntitySyncItem(c, null, c, null, null, null, null, 1, null, null, null, new SyncVersionRef(AT, 1L))).toList();
        assertThat(resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(source, code), items, "1"), null)
            .detail().appliedCount()).isEqualTo(4);
        return f;
    }

    private void bind(Fixture f) { AccessRequestContext.bind(RequestContext.service(1L, f.source())); }

    private Dependency dep(Fixture f, String key, String from, String to, String trigger, String required) {
        return new Dependency(key, new ResourceKey(f.code(), from, null), List.of(trigger),
            List.of(new Requirement(new ResourceKey(f.code(), to, null), List.of(required))), null);
    }

    private void publish(Fixture f, Dependency... dependencies) {
        bind(f);
        assertThat(manifests.fullSync(1L, new PermissionManifestReq(1, "1", "original", List.of(dependencies)))
            .detail().failedCount()).isZero();
    }

    private void publishEmpty(Fixture f, int generation) {
        bind(f);
        // schemaVersion 恒 1；发布代次（publicationGeneration）承载排序
        assertThat(manifests.fullSync(1L, new PermissionManifestReq(1, Integer.toString(generation), Integer.toString(generation), List.of()))
            .detail().failedCount()).isZero();
    }

    /** 内联条件定义：表达式带 tag，使不同用例的内联条件规范化哈希互不相同。 */
    private ApplyGrantPlanReq.InlineConditionDef inline(String tag) {
        return new ApplyGrantPlanReq.InlineConditionDef("resource.code != '" + tag + "'");
    }

    private void grantTo(Fixture f, String resourceCode, String operationCode, ApplyGrantPlanReq.InlineConditionDef inlineCondition) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grants.applyGrantPlan(1L, new ApplyGrantPlanReq(null, f.roleTypeCode(), f.roleExternal(), grantVersion(f.roleTypeCode(), f.roleExternal()),
            new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                new ApplyGrantPlanReq.GrantRecordKey(f.code(), resourceCode, "default", operationCode,
                    ScopeMode.INSTANCE, null, inlineCondition, null), null, null)), null, null)));
    }

    private void revoke(Fixture f, long permissionId) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grants.applyGrantPlan(1L, new ApplyGrantPlanReq(null, f.roleTypeCode(), f.roleExternal(), grantVersion(f.roleTypeCode(), f.roleExternal()),
            new ApplyGrantPlanReq.GrantPlan(null, null, List.of(permissionId))));
    }

    /** 测试内建的自定义角色类型（is_system=false）；类型值取 70000 起的独立号段，避开预置值与资源类型号段。 */
    private String insertCustomRoleType() {
        String typeCode = "AG_ROLE_" + nextType;
        jdbc.update("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name) VALUES(1,'role_type',?,?,'autogrant role')",
                typeCode, 70000 + nextRoleType++);
        return typeCode;
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private long resourceId(Fixture f, String code) {
        return jdbc.queryForObject("SELECT id FROM resource_entity WHERE tenant_id=1 AND resource_type=? AND code=? AND code_type='default' AND delete_flag=0", Long.class, f.type(), code);
    }

    private long manualPermId(Fixture f, String resourceCode, String operationCode) {
        return jdbc.queryForObject("SELECT id FROM role_resource_permission WHERE abstract_role_id=? AND resource_entity_id=? AND operation_permission_id=? AND COALESCE(grant_source,'MANUAL')='MANUAL' AND delete_flag=0", Long.class, f.roleId(), resourceId(f, resourceCode), operationId(f, operationCode));
    }

    /** MANUAL 行 ID：inlineHash 为空取无条件行（公共/内联条件列皆空），否则取带该内联哈希的行。 */
    private long manualPermId(Fixture f, String resourceCode, String operationCode, String inlineHash) {
        if (inlineHash == null) {
            return jdbc.queryForObject("SELECT id FROM role_resource_permission WHERE abstract_role_id=? AND resource_entity_id=? AND operation_permission_id=? AND condition_id IS NULL AND inline_condition_hash IS NULL AND COALESCE(grant_source,'MANUAL')='MANUAL' AND delete_flag=0", Long.class, f.roleId(), resourceId(f, resourceCode), operationId(f, operationCode));
        }
        return jdbc.queryForObject("SELECT id FROM role_resource_permission WHERE abstract_role_id=? AND resource_entity_id=? AND operation_permission_id=? AND inline_condition_hash=? AND COALESCE(grant_source,'MANUAL')='MANUAL' AND delete_flag=0", Long.class, f.roleId(), resourceId(f, resourceCode), operationId(f, operationCode), inlineHash);
    }

    /** 目标角色唯一带内联条件的种子行的规范化哈希。 */
    private String inlineHashOf(Fixture f, String tag) {
        return jdbc.queryForObject("SELECT inline_condition_hash FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? "
            + "AND inline_condition=? AND COALESCE(grant_source,'MANUAL')='MANUAL' AND delete_flag=0", String.class,
            f.roleId(), "resource.code != \"" + tag + "\"");
    }

    private long inlineGrantCount(Fixture f) {
        return jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? "
            + "AND inline_condition IS NOT NULL AND delete_flag=0", Long.class, f.roleId());
    }

    private long conditionRows() {
        return jdbc.queryForObject("SELECT count(*) FROM permission_condition WHERE tenant_id=1 AND delete_flag=0", Long.class);
    }

    private List<String> autoFacts(Fixture f) {
        return facts(f, "AUTO_DEP");
    }

    private List<String> manualFacts(Fixture f) {
        return facts(f, "MANUAL");
    }

    private List<String> facts(Fixture f, String source) {
        var rows = jdbc.queryForList("""
                SELECT r.code AS code, op.code AS operation, p.condition_id AS cond, p.inline_condition_hash AS inline
                FROM role_resource_permission p
                JOIN resource_entity r ON r.id = p.resource_entity_id
                JOIN operation_permission op ON op.id = p.operation_permission_id
                WHERE p.tenant_id=1 AND p.abstract_role_id=? AND p.delete_flag=0
                  AND COALESCE(p.grant_source,'MANUAL')=? ORDER BY r.code, op.code
                """, f.roleId(), source);
        List<String> result = new ArrayList<>();
        for (var row : rows) {
            String fact = row.get("code") + ":" + row.get("operation");
            Object cond = row.get("cond");
            if (cond != null) {
                fact = fact + "#" + ((Number) cond).longValue();
            } else if (row.get("inline") != null) {
                fact = fact + "#" + row.get("inline");
            }
            result.add(fact);
        }
        return result;
    }

    private Map<String, Object> autoRow(Fixture f, String code, String operationCode) {
        return jdbc.queryForMap("SELECT * FROM role_resource_permission WHERE abstract_role_id=? AND resource_entity_id=? AND operation_permission_id=? AND grant_source='AUTO_DEP' AND delete_flag=0", f.roleId(), resourceId(f, code), operationId(f, operationCode));
    }

    /** 操作 ID（T-ACCESS-172：授权行引用 operation_permission.id，按业务键解析）。 */
    private long operationId(Fixture f, String operationCode) {
        return OperationFixtures.operationId(jdbc, 1L, f.type(), operationCode);
    }

    private void softDeleteGrantRows(Fixture f, String operationCode) {
        jdbc.update("UPDATE role_resource_permission SET delete_flag=id, deleted_at=now() WHERE tenant_id=1 AND resource_type=? AND operation_permission_id=? AND delete_flag=0",
            f.type(), operationId(f, operationCode));
    }

    private cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp single(Fixture f, String action, String code, int generation, int status) {
        bind(f);
        return resources.sync(1L, new ResourceEntitySyncReq(action, f.code(), code, null, code, null, null, null, null,
            status, null, f.source(), null, null, new SyncVersionRef(AT, (long) generation), Integer.toString(generation)), null);
    }

    /** 完整清单 a/b/c/d：仅 changed 资源携带指定状态，其余保持启用；代次与逐键版本同取 generation。 */
    private cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp fullSyncWithStatus(Fixture f, int generation, String changed, int status) {
        bind(f);
        var items = List.of("a", "b", "c", "d").stream()
            .map(c -> new ResourceEntitySyncItem(c, null, c, null, null, null, null, c.equals(changed) ? status : 1,
                null, null, null, new SyncVersionRef(AT, (long) generation))).toList();
        return resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(), f.code()), items,
            Integer.toString(generation)), null);
    }

    private int resourceStatus(Fixture f, String code) {
        return jdbc.queryForObject("SELECT status FROM resource_entity WHERE tenant_id=1 AND resource_type=? AND code=? AND code_type='default' AND delete_flag=0",
            Integer.class, f.type(), code);
    }

    /** 目标角色的当前授权版本：提交授权计划时作为期望版本携带（T-ACCESS-171）。 */
    private long grantVersion(String roleTypeCode, String roleExternalId) {
        return roleGrantVersionDomainService.currentVersion(1L,
            grantVersionTypeResolution.resolveRoleId(1L, roleTypeCode, roleExternalId, null));
    }
}
