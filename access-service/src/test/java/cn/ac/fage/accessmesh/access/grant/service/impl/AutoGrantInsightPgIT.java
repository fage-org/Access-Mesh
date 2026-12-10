package cn.ac.fage.accessmesh.access.grant.service.impl;

import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.dto.req.GrantPlanPreviewRequest;
import cn.ac.fage.accessmesh.access.grant.dto.req.PreviewGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.dto.resp.GrantPlanPreviewResp;
import cn.ac.fage.accessmesh.access.grant.service.PermissionGrantAppService;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.resource.dto.req.AutoGrantExplainReq;
import cn.ac.fage.accessmesh.access.resource.dto.resp.AutoGrantExplainResp;
import cn.ac.fage.accessmesh.access.resource.dto.resp.DependencyDeclarationStatusResp;
import cn.ac.fage.accessmesh.access.resource.service.DependencyAppService;
import cn.ac.fage.accessmesh.access.resource.service.PermissionManifestAppService;
import cn.ac.fage.accessmesh.access.resource.service.ResourceEntitySyncAppService;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntityFullSyncReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncItem;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceEntitySyncScope;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

/**
 * T-PERM-073 按需来源解释、授撤影响预览与声明诊断验收（真实 PG/Redis + 真实链路）。
 * <p>
 * 覆盖契约 §12.3.1（explain 共享 DAG/截断/漂移/声明引用/门禁/目标解析）、§11.4.1
 * （preview added/removed/retained + INLINE 内联条件哈希身份 + 只读零残留 + 漂移标识 +
 * 保存同源门禁）、§12.3（declaration-status 拒绝原因与发布状态）与设计 §13（对账只读
 * 发现：desired/actual 漂移与声明↔编译边一致）。物化事实行由 072 PgIT 锁定，此处断言
 * 解释/预览/对账输出。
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
class AutoGrantInsightPgIT {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 9, 21, 0, 0);
    private static int nextType = 2100;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) { ItInfra.register(registry, AutoGrantInsightPgIT.class); }
    @Autowired private PermissionGrantAppService grants;
    @Autowired private DependencyAppService dependencies;
    @Autowired private PermissionManifestAppService manifests;
    @Autowired private ResourceEntitySyncAppService resources;

    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private QueryGate engine;
    @Autowired private cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService grantVersionTypeResolution;
    @Autowired private cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    @BeforeEach void allowManagement() {
        doReturn(true).when(engine).hasPermissionByCode(anyLong(), any(), anyString(), any(), anyString());
        doReturn(java.util.Set.of()).when(engine).getDeniedResourceCodes(any(), any(), any(), any(), any());
        jdbc.execute("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) SELECT 1,6,'bootstrap-admin','admin' WHERE NOT EXISTS (SELECT 1 FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0)");
    }
    @AfterEach void clear() { AccessRequestContext.clear(); }

    // ========== explain：共享 DAG ==========

    @Test void shouldExplainFullGraphWithEdgesAndDeclarationRefs() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        AutoGrantExplainResp resp = explain(f, null);
        assertThat(resp.driftDetected()).isFalse();
        assertThat(resp.truncated()).isFalse();
        assertThat(resp.totalNodeCount()).isEqualTo(3L);
        assertThat(resp.nodes()).extracting(AutoGrantExplainResp.Node::nodeKey)
            .containsExactly("n1", "n2", "n3");
        AutoGrantExplainResp.Node seed = findNode(resp, "a", "VIEW");
        assertThat(seed.explicitSeed()).isTrue();
        assertThat(seed.desired()).isFalse();
        assertThat(seed.seedRefs()).hasSize(1);
        assertThat(seed.actualPermissionIds()).isEmpty();
        AutoGrantExplainResp.Node middle = findNode(resp, "b", "READ");
        assertThat(middle.explicitSeed()).isFalse();
        assertThat(middle.desired()).isTrue();
        assertThat(middle.actualPermissionIds()).hasSize(1);
        AutoGrantExplainResp.Node leaf = findNode(resp, "c", "VIEW");
        assertThat(leaf.desired()).isTrue();
        assertThat(resp.edges()).hasSize(2);
        AutoGrantExplainResp.Node bNode = middle;
        assertThat(resp.edges()).anySatisfy(edge -> {
            assertThat(edge.toNodeKey()).isEqualTo(bNode.nodeKey());
            assertThat(edge.fromNodeKey()).isEqualTo(seed.nodeKey());
            assertThat(edge.triggerOperationCode()).isEqualTo("VIEW");
            assertThat(edge.declarationRefs()).hasSize(1);
            assertThat(edge.declarationRefs().get(0).declarationKey()).isEqualTo("ab");
            assertThat(edge.declarationRefs().get(0).sourceService()).isEqualTo(f.source());
        });
    }

    @Test void shouldPreserveIdentityOfValidTargetWithoutGrantsOrDependencies() {
        Fixture f = fixture();
        AutoGrantExplainResp resp = explain(f, target(f, "d", "VIEW", null));
        assertThat(resp.nodes()).singleElement().satisfies(node -> {
            assertThat(node.fact().resource().resourceTypeCode()).isEqualTo(f.code());
            assertThat(node.fact().resource().resourceCode()).isEqualTo("d");
            assertThat(node.fact().resource().codeType()).isEqualTo("default");
            assertThat(node.fact().operationCode()).isEqualTo("VIEW");
            assertThat(node.desired()).isFalse();
            assertThat(node.actualPermissionIds()).isEmpty();
        });
        assertThat(resp.driftDetected()).isFalse();
    }

    @Test void shouldExcludeNonParticipatingSeedsFromFullView() {
        // 定案 B（2026-09-21）：无 target 全集仅含参与推导的种子——d:VIEW 无任何依赖边，
        // 不进解释视图（防大授权量角色孤点淹没推导链并吃掉 maxNodes 预算）
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        grantTo(f, "d", "VIEW", null);
        AutoGrantExplainResp resp = explain(f, null);
        assertThat(nodeFacts(resp)).containsExactlyInAnyOrder("a:VIEW", "b:READ");
        assertThat(resp.totalNodeCount()).isEqualTo(2L);
    }

    @Test void shouldExplainTargetAsBackwardClosureOnly() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        AutoGrantExplainResp resp = explain(f, target(f, "b", "READ", null));
        assertThat(resp.totalNodeCount()).isEqualTo(2L);
        assertThat(nodeFacts(resp)).containsExactlyInAnyOrder("a:VIEW", "b:READ");
        assertThat(resp.edges()).hasSize(1);
        assertThat(resp.edges().get(0).toNodeKey()).isEqualTo(findNode(resp, "b", "READ").nodeKey());
    }

    @Test void shouldMarkTruncationWithoutLyingAboutTotals() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        AutoGrantExplainResp resp = dependencies.explainAutoGrant(1L, new AutoGrantExplainReq(
            null, "BASIC_ROLE", f.roleExternal(), null, null, 1, null));
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.totalNodeCount()).isEqualTo(3L);
        assertThat(resp.nodes()).hasSize(1);
        assertThat(resp.edges()).isEmpty();
    }

    @Test void shouldKeepExplainTargetInOutputUnderNodeTruncation() {
        // target 模式目标保底入选（2026-09-21 贴回外评拍板）：maxNodes 不足时名额被祖先
        // 按资源 id 升序占满，旧形态会把查询目标 C 挤出输出（只剩 A）
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        AutoGrantExplainResp resp = dependencies.explainAutoGrant(1L, new AutoGrantExplainReq(
            null, "BASIC_ROLE", f.roleExternal(), target(f, "c", "VIEW", null), null, 1, null));
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.totalNodeCount()).isEqualTo(3L);
        assertThat(resp.nodes()).hasSize(1);
        assertThat(nodeFacts(resp)).containsExactly("c:VIEW");
    }

    @Test void shouldFlagDriftAndOrphanActualNodes() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        // 漂移①：删掉应有的 AUTO 行（desired 有、actual 无）
        jdbc.update("UPDATE role_resource_permission SET delete_flag=id, deleted_at=now() WHERE tenant_id=1 AND abstract_role_id=? AND grant_source='AUTO_DEP' AND delete_flag=0", f.roleId());
        // 漂移②：直插无来源 AUTO 行（孤立 actual）
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,?,?,?,false,false,'AUTO_DEP')",
            f.roleId(), resourceId(f, "d"), f.type(), operationId(f, "READ"));
        AutoGrantExplainResp resp = explain(f, null);
        assertThat(resp.driftDetected()).isTrue();
        AutoGrantExplainResp.Node missing = findNode(resp, "b", "READ");
        assertThat(missing.desired()).isTrue();
        assertThat(missing.actualPermissionIds()).isEmpty();
        AutoGrantExplainResp.Node orphan = findNode(resp, "d", "READ");
        assertThat(orphan.desired()).isFalse();
        assertThat(orphan.explicitSeed()).isFalse();
        assertThat(orphan.actualPermissionIds()).hasSize(1);
    }

    @Test void shouldEnforceExplainGateAndRejectUnknownRole() {
        Fixture f = fixture();
        doReturn(false).when(engine).hasPermissionByCode(anyLong(), any(), eq("DEPENDENCY"), any(), any());
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        assertThatThrownBy(() -> dependencies.explainAutoGrant(1L,
            new AutoGrantExplainReq(null, "BASIC_ROLE", f.roleExternal(), null, null, null, null)))
            .isInstanceOf(SecurityException.class);
        doReturn(true).when(engine).hasPermissionByCode(anyLong(), any(), anyString(), any(), anyString());
        assertThatThrownBy(() -> dependencies.explainAutoGrant(1L,
            new AutoGrantExplainReq(null, "BASIC_ROLE", "no-such-role", null, null, null, null)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20001);
    }

    @Test void shouldRejectExplainTargetResolutionFailures() {
        Fixture f = fixture();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        // 操作码任何类型都不存在 → 20005
        assertThatThrownBy(() -> explain(f, target(f, "a", "NOPE", null)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20005);
        // 操作码存在于其他类型、目标类型下没有同码定义 → 20005
        //（CREATE 在预置类型上有定义，夹具类型只定义了 VIEW/READ；T-PERM-125 起不再区分，旧实现返回 20008）
        assertThatThrownBy(() -> explain(f, target(f, "a", "CREATE", null)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20005);
        // 资源不存在 → 20004
        assertThatThrownBy(() -> explain(f, target(f, "missing", "VIEW", null)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20004);
        // 条件不存在 → 20006
        assertThatThrownBy(() -> explain(f, target(f, "a", "VIEW", 999999999L)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20006);
        // 公共条件 ID 与内联条件哈希只能二选一 → 20027
        assertThatThrownBy(() -> explain(f, new AutoGrantExplainReq.Target(f.code(), "a", "default", "VIEW", 1L, "a".repeat(64))))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20027);
    }

    // ========== preview：授撤影响 ==========

    @Test void shouldPreviewRetainedWhenOtherExplicitSourceRemains() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "cb", "c", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        grantTo(f, "c", "VIEW", null);
        GrantPlanPreviewResp resp = previewRemove(f, manualPermId(f, "a", "VIEW"));
        assertThat(resp.advisory()).isTrue();
        assertThat(resp.driftDetected()).isFalse();
        assertThat(resp.truncated()).isFalse();
        assertThat(factsOf(resp.removed())).isEmpty();
        assertThat(factsOf(resp.added())).isEmpty();
        assertThat(factsOf(resp.retained())).containsExactly("b:READ");
        // 保留事实的存续来源指向另一显式授权 c:VIEW
        GrantPlanPreviewResp.FactElement retained = resp.retained().get(0);
        assertThat(retained.seeds()).hasSize(1);
        assertThat(retained.seeds().get(0).permissionId()).isEqualTo(manualPermId(f, "c", "VIEW"));
        assertThat(retained.seeds().get(0).requestItemRef()).isNull();
        assertThat(retained.fact().operationCode()).isEqualTo("READ");
        assertThat(retained.fact().conditionRef().kind()).isEqualTo("NONE");
        assertThat(resp.totalCount()).isEqualTo(1L);
    }

    @Test void shouldPreviewRemovedOnLastSourceWithdraw() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        GrantPlanPreviewResp resp = previewRemove(f, manualPermId(f, "a", "VIEW"));
        assertThat(factsOf(resp.retained())).isEmpty();
        assertThat(factsOf(resp.added())).isEmpty();
        assertThat(factsOf(resp.removed())).containsExactly("b:READ");
        assertThat(resp.removed().get(0).seeds()).hasSize(1);
        assertThat(resp.removed().get(0).seeds().get(0).permissionId())
            .isEqualTo(manualPermId(f, "a", "VIEW"));
    }

    @Test void shouldReportPerGroupTotalsUnderTruncation() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "bc", "b", "c", "READ", "VIEW"));
        grantTo(f, "a", "VIEW", null);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        GrantPlanPreviewResp resp = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, List.of(manualPermId(f, "a", "VIEW")))), 1));
        // removed 全集 {b:READ, c:VIEW} 超预算 1：分组完整数不受截断影响（removedTotal=2 而非输出数 1）
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.totalCount()).isEqualTo(2L);
        assertThat(resp.removedTotal()).isEqualTo(2L);
        assertThat(resp.addedTotal()).isZero();
        assertThat(resp.retainedTotal()).isZero();
        assertThat(resp.removed()).hasSize(1);
        assertThat(resp.added()).isEmpty();
        assertThat(resp.retained()).isEmpty();
    }

    @Test void shouldPreviewAddedFactWithInlineHashIdentity() {
        Fixture f = fixture();
        long conditionsBefore = conditionRows();
        long grantsBefore = grantRows(f);
        publish(f, dep(f, "db", "d", "b", "VIEW", "READ"));
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        GrantPlanPreviewResp resp = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(), new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(new ApplyGrantPlanReq.GrantRecordKey(
                    f.code(), "d", "default", "VIEW", ScopeMode.INSTANCE, null, inline("pv-inline"), null),
                    null, null)), null, null)), null));
        assertThat(factsOf(resp.added())).containsExactly("b:READ#creates[0]");
        GrantPlanPreviewResp.FactElement added = resp.added().get(0);
        // 内联条件身份 = 规范化表达式的 SHA-256（预览与保存后一致，不再有合成临时 ID）；
        // requestItemRef 指向首次引入该表达式的计划条目
        assertThat(added.fact().conditionRef().kind()).isEqualTo("INLINE");
        assertThat(added.fact().conditionRef().requestItemRef()).isEqualTo("creates[0]");
        assertThat(added.fact().conditionRef().conditionId()).isNull();
        assertThat(added.fact().conditionRef().inlineConditionHash())
            .isEqualTo(sha256("resource.code != \"pv-inline\"")).hasSize(64);
        assertThat(added.seeds()).hasSize(1);
        assertThat(added.seeds().get(0).permissionId()).isNull();
        assertThat(added.seeds().get(0).requestItemRef()).isEqualTo("creates[0]");
        // 预览零残留：授权行与条件表都无写入
        assertThat(grantRows(f)).isEqualTo(grantsBefore);
        assertThat(conditionRows()).isEqualTo(conditionsBefore);
    }

    @Test void shouldRenderPersistedInlineIdentityWithoutPlanItemRef() {
        // 已落库的内联条件：身份仍是哈希，但不挂计划条目；保存前后同一表达式身份不变
        Fixture f = fixture();
        publish(f, dep(f, "db", "d", "b", "VIEW", "READ"));
        grantTo(f, "d", "VIEW", inline("pv-saved"));
        GrantPlanPreviewResp.EffectiveSource source = findEffective(previewEmpty(f), false, "d", "VIEW").sources().get(0);
        assertThat(source.conditionRef().kind()).isEqualTo("INLINE");
        assertThat(source.conditionRef().inlineConditionHash())
            .isEqualTo(sha256("resource.code != \"pv-saved\""));
        assertThat(source.conditionRef().requestItemRef()).isNull();
        assertThat(source.seed().permissionId()).isNotNull();
    }

    @Test void shouldPreviewWithoutAnyDatabaseWrites() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        long permCount = jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? AND delete_flag=0", Long.class, f.roleId());
        long condCount = jdbc.queryForObject("SELECT count(*) FROM permission_condition WHERE tenant_id=1 AND delete_flag=0", Long.class);
        previewRemove(f, manualPermId(f, "a", "VIEW"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? AND delete_flag=0", Long.class, f.roleId()))
            .isEqualTo(permCount);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM permission_condition WHERE tenant_id=1 AND delete_flag=0", Long.class))
            .isEqualTo(condCount);
    }

    @Test void shouldPreviewFlagExistingDriftSeparatelyFromPlanImpact() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        grantTo(f, "a", "VIEW", null);
        // 现有漂移：直插无来源 AUTO 行；计划本身零影响（移除不存在的种子→ 空计划拒绝，改用合法零影响计划：
        // 对 b 授 MANUAL（creates）不影响自动事实集合）
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,?,?,?,false,false,'AUTO_DEP')",
            f.roleId(), resourceId(f, "d"), f.type(), operationId(f, "READ"));
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        GrantPlanPreviewResp resp = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(), new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(new ApplyGrantPlanReq.GrantRecordKey(
                    f.code(), "b", "default", "READ", ScopeMode.INSTANCE, null, null, null), null, null)),
                null, null)), null));
        assertThat(resp.driftDetected()).isTrue();
        assertThat(resp.totalCount()).isZero();
        assertThat(resp.removed()).isEmpty();
        assertThat(resp.added()).isEmpty();
        assertThat(resp.retained()).isEmpty();
    }

    @Test void shouldRenderOperationCodeForOrphanAutoDepWhenTypeHasNoCompiledEdges() {
        // 未发布任何依赖边：该资源类型不在 graph.catalogs() 内；直插漂移的孤立 AUTO_DEP 行后，
        // explain 仍须经兜底反查渲染出完整 operationCode（不得为 null）
        Fixture f = fixture();
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,?,?,?,false,false,'AUTO_DEP')",
            f.roleId(), resourceId(f, "d"), f.type(), operationId(f, "READ"));
        AutoGrantExplainResp resp = explain(f, null);
        assertThat(resp.driftDetected()).isTrue();
        assertThat(resp.nodes()).hasSize(1);
        AutoGrantExplainResp.Node orphan = resp.nodes().get(0);
        assertThat(orphan.desired()).isFalse();
        assertThat(orphan.fact().resource().resourceCode()).isEqualTo("d");
        assertThat(orphan.fact().operationCode()).isEqualTo("READ");
    }

    @Test void shouldEnforcePreviewGateAndDisabledRole() {
        Fixture f = fixture();
        grantTo(f, "a", "VIEW", null);
        long permissionId = manualPermId(f, "a", "VIEW");
        doReturn(false).when(engine).hasPermissionByCode(anyLong(), any(), eq("ROLE"), anyString(), eq("MANAGE"));
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        assertThatThrownBy(() -> previewRemove(f, permissionId))
            .isInstanceOf(SecurityException.class);
        doReturn(true).when(engine).hasPermissionByCode(anyLong(), any(), anyString(), any(), anyString());
        jdbc.update("UPDATE abstract_role SET status=0 WHERE id=?", f.roleId());
        assertThatThrownBy(() -> previewRemove(f, permissionId))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .extracting("errorCode").isEqualTo(20003);
    }

    // ========== 生效集合段（T-ACCESS-174） ==========

    @Test void shouldPreviewEffectiveSetWithClosureInheritanceAndAutoDep() {
        Fixture f = fixture();
        OperationFixtures.insertOperation(jdbc, 1L, f.type(), "MANAGE");
        OperationFixtures.imply(jdbc, 1L, f.type(), "MANAGE", "VIEW");
        grantOperatorTypeAll(f, "MANAGE");
        // 资源树重排：a 为 b 的父（fixture 首次同步为平铺）
        bind(f);
        var items = List.of(
            new ResourceEntitySyncItem("a", null, "a", null, null, null, null, 1, null, null, null, new SyncVersionRef(AT, 2L)),
            new ResourceEntitySyncItem("b", null, "b", f.code(), "a", null, null, 1, null, null, null, new SyncVersionRef(AT, 2L)));
        assertThat(resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(), f.code()), items, "2"), null)
            .detail().appliedCount()).isEqualTo(2);
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grantTo(f, "a", "MANAGE", null);

        GrantPlanPreviewResp resp = previewEmpty(f);
        assertThat(resp.effectiveTruncated()).isFalse();
        assertThat(resp.effectiveTotal()).isEqualTo(5L);

        // (a, MANAGE)：直接授予（两段均为空）
        GrantPlanPreviewResp.EffectiveElement direct = findEffective(resp, false, "a", "MANAGE");
        assertThat(direct.sources()).hasSize(1);
        assertThat(direct.sources().get(0).seed().permissionId()).isEqualTo(manualPermId(f, "a", "MANAGE"));
        assertThat(direct.sources().get(0).grantSource()).isEqualTo("MANUAL");
        assertThat(direct.sources().get(0).inheritedFrom()).isNull();
        assertThat(direct.sources().get(0).viaOperationCode()).isNull();
        assertThat(direct.sources().get(0).createdAt()).isNotNull();

        // (a, VIEW)：操作覆盖段（MANAGE 蕴含 VIEW）
        GrantPlanPreviewResp.EffectiveSource opCovered = findEffective(resp, false, "a", "VIEW").sources().get(0);
        assertThat(opCovered.viaOperationCode()).isEqualTo("MANAGE");
        assertThat(opCovered.inheritedFrom()).isNull();

        // (b, MANAGE)：资源继承段（父 a 授权作用于子孙，闭包成员自身）
        GrantPlanPreviewResp.EffectiveSource resInherited = findEffective(resp, false, "b", "MANAGE").sources().get(0);
        assertThat(resInherited.inheritedFrom()).isNotNull();
        assertThat(resInherited.inheritedFrom().resourceCode()).isEqualTo("a");
        assertThat(resInherited.viaOperationCode()).isNull();

        // (b, VIEW)：两段叠加（资源继承自 a + 操作覆盖自 MANAGE）
        GrantPlanPreviewResp.EffectiveSource twoSegment = findEffective(resp, false, "b", "VIEW").sources().get(0);
        assertThat(twoSegment.inheritedFrom().resourceCode()).isEqualTo("a");
        assertThat(twoSegment.viaOperationCode()).isEqualTo("MANAGE");

        // (b, READ)：AUTO_DEP 推导投影（a:MANAGE 覆盖触发操作 VIEW → 派生 b:READ）
        GrantPlanPreviewResp.EffectiveSource autoDep = findEffective(resp, false, "b", "READ").sources().get(0);
        assertThat(autoDep.grantSource()).isEqualTo("AUTO_DEP");
        assertThat(autoDep.seed().permissionId()).isNotNull();
        assertThat(autoDep.inheritedFrom()).isNull();
        assertThat(autoDep.viaOperationCode()).isNull();
    }

    @Test void shouldPreviewEffectiveAllRowWithoutTreeExpansion() {
        Fixture f = fixture();
        OperationFixtures.insertOperation(jdbc, 1L, f.type(), "MANAGE");
        OperationFixtures.imply(jdbc, 1L, f.type(), "MANAGE", "VIEW");
        grantOperatorTypeAll(f, "MANAGE");
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grants.applyGrantPlan(1L, new ApplyGrantPlanReq(null, "BASIC_ROLE", f.roleExternal(), grantVersion("BASIC_ROLE", f.roleExternal()),
            new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                new ApplyGrantPlanReq.GrantRecordKey(f.code(), null, null, "MANAGE", ScopeMode.ALL, null, null, null),
                null, null)), null, null)));

        GrantPlanPreviewResp resp = previewEmpty(f);
        // ALL 行：MANAGE 直接 + VIEW 操作覆盖；不向实例行展开（节点段为空、resourceCode/codeType 为 null）
        // 回归锁：无实例行且无依赖边时 target.resourceTypeCode 仍必须正确反解，不得为 null
        assertThat(resp.effectiveTotal()).isEqualTo(2L);
        GrantPlanPreviewResp.EffectiveElement allManage = findEffective(resp, true, null, "MANAGE");
        assertThat(allManage.target().resourceTypeCode()).isEqualTo(f.code());
        assertThat(allManage.target().resourceCode()).isNull();
        assertThat(allManage.target().codeType()).isNull();
        assertThat(allManage.sources()).hasSize(1);
        assertThat(allManage.sources().get(0).viaOperationCode()).isNull();
        GrantPlanPreviewResp.EffectiveElement allViewElement = findEffective(resp, true, null, "VIEW");
        assertThat(allViewElement.target().resourceTypeCode()).isEqualTo(f.code());
        GrantPlanPreviewResp.EffectiveSource allView = allViewElement.sources().get(0);
        assertThat(allView.viaOperationCode()).isEqualTo("MANAGE");
        assertThat(allView.inheritedFrom()).isNull();
    }

    @Test void shouldResolveResourceTypeCodeForPlannedAllCreateWithoutGraphOrInstances() {
        Fixture f = fixture();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        GrantPlanPreviewResp resp = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(), new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(new ApplyGrantPlanReq.GrantRecordKey(
                    f.code(), null, null, "VIEW", ScopeMode.ALL, null, null, null), null, null)),
                null, null)), null, f.code(), false, true));
        assertThat(resp.effectiveTotal()).isEqualTo(1L);
        GrantPlanPreviewResp.EffectiveElement plannedAll = findEffective(resp, true, null, "VIEW");
        assertThat(plannedAll.target().resourceTypeCode()).isEqualTo(f.code());
        assertThat(plannedAll.sources().get(0).seed().requestItemRef()).isEqualTo("creates[0]");
    }

    @Test void shouldFilterEffectiveByResourceTypeAndRespectSectionFlags() {
        Fixture f1 = fixture();
        // 第二资源类型（同角色授权）：验证单类型过滤不互相挤爆 maxItems 预算，且分段开关生效
        int type2 = nextType++;
        String code2 = "ZZ_TYPE_" + type2;
        String source2 = "insight-second-" + UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'second')", source2);
        jdbc.update("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name,managed_mode,sync_source_service) VALUES(1,'resource_type',?,?,'second','SYNC',?)",
            code2, type2, source2);
        OperationFixtures.insertOperation(jdbc, 1L, type2, "VIEW");
        Long operatorRoleId = jdbc.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0", Long.class);
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,NULL,?,?,true,true,'MANUAL')",
            operatorRoleId, type2, OperationFixtures.operationId(jdbc, 1L, type2, "VIEW"));
        AccessRequestContext.bind(RequestContext.service(1L, source2));
        resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(source2, code2),
            List.of(new ResourceEntitySyncItem("z1", null, "z1", null, null, null, null, 1, null, null, null, new SyncVersionRef(AT, 1L))), "1"), null);

        publish(f1, dep(f1, "ab", "a", "b", "VIEW", "READ"));
        // f1 产生 4 个单元格（a:VIEW + c:VIEW + d:VIEW + b:READ），f2 产生 1 个单元格（z1:VIEW）
        grantTo(f1, "a", "VIEW", null);
        grantTo(f1, "c", "VIEW", null);
        grantTo(f1, "d", "VIEW", null);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grants.applyGrantPlan(1L, new ApplyGrantPlanReq(null, "BASIC_ROLE", f1.roleExternal(), grantVersion("BASIC_ROLE", f1.roleExternal()),
            new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                new ApplyGrantPlanReq.GrantRecordKey(code2, "z1", "default", "VIEW", ScopeMode.INSTANCE, null, null, null),
                null, null)), null, null)));

        // 全类型 maxItems=2：字母序靠前的 f1 占满预算，ZZ_TYPE 被截断丢出窗口
        GrantPlanPreviewResp unfiltered = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f1.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, null)), 2, null, true, true));
        assertThat(unfiltered.effectiveTruncated()).isTrue();
        assertThat(unfiltered.effective()).noneMatch(e -> code2.equals(e.target().resourceTypeCode()));

        // 单类型过滤 + includeImpact=false：仅返回 ZZ_TYPE 的 1 格且不截断，影响段跳过
        GrantPlanPreviewResp filtered = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f1.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, List.of(manualPermId(f1, "a", "VIEW")))),
            2, code2, false, true));
        assertThat(filtered.effectiveTruncated()).isFalse();
        assertThat(filtered.effectiveTotal()).isEqualTo(1L);
        assertThat(filtered.effective().get(0).target().resourceTypeCode()).isEqualTo(code2);
        assertThat(filtered.effective().get(0).target().resourceCode()).isEqualTo("z1");
        assertThat(filtered.totalCount()).isZero();
        assertThat(filtered.removed()).isEmpty();

        // 未知类型 fail-closed：返回空集
        GrantPlanPreviewResp unknownType = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f1.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, null)), 2000, "UNKNOWN_TYPE_XYZ", false, true));
        assertThat(unknownType.effective()).isEmpty();
        assertThat(unknownType.effectiveTotal()).isZero();

        // includeEffective=false：只算影响段（撤 a:VIEW 回收 b:READ），跳过生效集投影
        GrantPlanPreviewResp impactOnly = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f1.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, List.of(manualPermId(f1, "a", "VIEW")))),
            500, null, true, false));
        assertThat(impactOnly.removedTotal()).isEqualTo(1L);
        assertThat(impactOnly.effective()).isEmpty();
        assertThat(impactOnly.effectiveTotal()).isZero();
        assertThat(impactOnly.effectiveTruncated()).isFalse();
    }

    @Test void shouldPreviewEffectiveSetWithPlannedCreateSources() {
        Fixture f = fixture();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        GrantPlanPreviewResp resp = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(), new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(new ApplyGrantPlanReq.GrantRecordKey(
                    f.code(), "d", "default", "VIEW", ScopeMode.INSTANCE, null, inline("pv-eff"), null),
                    null, null)), null, null)), null));
        GrantPlanPreviewResp.EffectiveElement planned = findEffective(resp, false, "d", "VIEW");
        assertThat(planned.sources()).hasSize(1);
        GrantPlanPreviewResp.EffectiveSource source = planned.sources().get(0);
        assertThat(source.seed().permissionId()).isNull();
        assertThat(source.seed().requestItemRef()).isEqualTo("creates[0]");
        assertThat(source.grantSource()).isEqualTo("MANUAL");
        assertThat(source.conditionRef().kind()).isEqualTo("INLINE");
        assertThat(source.conditionRef().requestItemRef()).isEqualTo("creates[0]");
        assertThat(source.conditionRef().inlineConditionHash())
            .isEqualTo(sha256("resource.code != \"pv-eff\""));
        assertThat(source.createdAt()).isNull();
    }

    @Test void shouldGatePreviewByPlanShape() {
        Fixture f = fixture();
        grantTo(f, "a", "VIEW", null);
        long permissionId = manualPermId(f, "a", "VIEW");
        doReturn(false).when(engine).hasPermissionByCode(anyLong(), any(), eq("ROLE"), anyString(), eq("MANAGE"));
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        // 空 plan（纯读形态，授权矩阵生效视图）放行 ROLE:VIEW（T-ACCESS-174 分档门禁）
        assertThat(previewEmpty(f).advisory()).isTrue();
        // 携带计划变更保持 ROLE:MANAGE 与保存同源
        assertThatThrownBy(() -> previewRemove(f, permissionId))
            .isInstanceOf(SecurityException.class);
    }

    @Test void shouldRenderInheritedCellsForDescendantWithoutOwnRowOrGraphEdge() {
        // 评审 P1 回归锁：纯子孙资源（无授权行、非依赖图端点）的继承单元格必须渲染业务键——
        // 旧实现渲染上下文只装行资源∪图端点，子孙目标渲染为全空键、前端整体丢弃该格
        Fixture f = fixture();
        OperationFixtures.insertOperation(jdbc, 1L, f.type(), "MANAGE");
        OperationFixtures.imply(jdbc, 1L, f.type(), "MANAGE", "VIEW");
        grantOperatorTypeAll(f, "MANAGE");
        // 资源树重排：a 为 b 的父；不 publish 任何依赖 → b 不是依赖图端点
        bind(f);
        var items = List.of(
            new ResourceEntitySyncItem("a", null, "a", null, null, null, null, 1, null, null, null, new SyncVersionRef(AT, 2L)),
            new ResourceEntitySyncItem("b", null, "b", f.code(), "a", null, null, 1, null, null, null, new SyncVersionRef(AT, 2L)));
        assertThat(resources.fullSync(1L, new ResourceEntityFullSyncReq(new ResourceEntitySyncScope(f.source(), f.code()), items, "2"), null)
            .detail().appliedCount()).isEqualTo(2);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grantTo(f, "a", "MANAGE", null);

        GrantPlanPreviewResp resp = previewEmpty(f);
        // a:MANAGE（直接）+ a:VIEW（操作覆盖）+ b:MANAGE（资源继承）+ b:VIEW（两段叠加）
        assertThat(resp.effectiveTotal()).isEqualTo(4L);
        assertThat(resp.effectiveTruncated()).isFalse();
        GrantPlanPreviewResp.EffectiveSource inherited = findEffective(resp, false, "b", "VIEW").sources().get(0);
        assertThat(inherited.inheritedFrom()).isNotNull();
        assertThat(inherited.inheritedFrom().resourceCode()).isEqualTo("a");
        assertThat(inherited.viaOperationCode()).isEqualTo("MANAGE");
    }

    @Test void shouldPreviewEffectiveChildCountInPostPlanSemantics() {
        // 评审 P3 回归锁：既有父的子权限计数取计划后口径——计划删除的子行不计
        Fixture f = fixture();
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grantTo(f, "a", "VIEW", null);
        long parentId = manualPermId(f, "a", "VIEW");
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source,depend_on) VALUES (1,?,?,?,?,false,false,'MANUAL',?)",
            f.roleId(), resourceId(f, "b"), f.type(), operationId(f, "READ"), parentId);
        long childId = jdbc.queryForObject("SELECT id FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? AND depend_on=?", Long.class, f.roleId(), parentId);
        // 基线：父来源 childCount=1
        assertThat(findEffective(previewEmpty(f), false, "a", "VIEW").sources().get(0).childCount()).isEqualTo(1);
        // 计划删除子权限 → 父来源计数归零（旧实现仍按计划前 view.rows() 计 1）
        assertThat(findEffective(previewRemove(f, childId), false, "a", "VIEW").sources().get(0).childCount()).isZero();
    }

    // ========== declaration-status：声明诊断 ==========

    @Test void shouldExposeDeclarationStatusWithRejectReasonAndSyncState() {
        Fixture f = fixture();
        bind(f);
        // 一条合法声明 + 一条目标缺失声明（RESOURCE_MISSING → REJECTED，诊断行保留）
        assertThat(manifests.fullSync(1L, new PermissionManifestReq(1, "1", "original", List.of(
                dep(f, "ab", "a", "b", "VIEW", "READ"),
                dep(f, "az", "a", "zzz", "VIEW", "READ"))))
            .detail().failedCount()).isEqualTo(1);
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        DependencyDeclarationStatusResp resp = dependencies.declarationStatus(1L,
            new cn.ac.fage.accessmesh.access.resource.dto.req.DependencyDeclarationStatusReq(f.source()));
        assertThat(resp.manifestSyncs()).hasSize(1);
        assertThat(resp.manifestSyncs().get(0).sourceService()).isEqualTo(f.source());
        assertThat(resp.manifestSyncs().get(0).syncStatus()).isIn("SUCCESS", "PARTIAL");
        assertThat(resp.declarations()).hasSize(2);
        DependencyDeclarationStatusResp.DeclarationItem rejected = resp.declarations().stream()
            .filter(item -> "REJECTED".equals(item.compileStatus())).findFirst().orElseThrow();
        assertThat(rejected.rejectReason()).isEqualTo("RESOURCE_MISSING");
        assertThat(rejected.sourceResourceCode()).isEqualTo("a");
        assertThat(rejected.targetResourceCode()).isEqualTo("zzz");
        assertThat(rejected.requiredOperationCodes()).containsExactly("READ");
        DependencyDeclarationStatusResp.DeclarationItem resolved = resp.declarations().stream()
            .filter(item -> "RESOLVED".equals(item.compileStatus())).findFirst().orElseThrow();
        assertThat(resolved.rejectReason()).isNull();
        assertThat(resolved.targetResourceCode()).isEqualTo("b");
    }

    @Test void shouldAttributeEdgeDeclarationsToTheirTargetOperation() {
        Fixture f = fixture();
        OperationFixtures.insertOperation(jdbc, 1L, f.type(), "DELETE");
        // 同资源对（a→b@VIEW）两条声明：目标操作分别为 READ 与 DELETE——编译器按目标操作各出一条边、
        // 推导出两个目标事实；每条推导边的声明引用只能挂声明了该目标操作的原始声明
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"), dep(f, "ab2", "a", "b", "VIEW", "DELETE"));
        grantTo(f, "a", "VIEW", null);
        AutoGrantExplainResp resp = explain(f, null);
        AutoGrantExplainResp.Node readNode = findNode(resp, "b", "READ");
        AutoGrantExplainResp.Node deleteNode = findNode(resp, "b", "DELETE");
        assertThat(resp.edges()).hasSize(2);
        assertThat(resp.edges()).anySatisfy(edge -> {
            assertThat(edge.toNodeKey()).isEqualTo(readNode.nodeKey());
            assertThat(edge.declarationRefs())
                .extracting(AutoGrantExplainResp.DeclarationRef::declarationKey)
                .containsExactly("ab");
        });
        assertThat(resp.edges()).anySatisfy(edge -> {
            assertThat(edge.toNodeKey()).isEqualTo(deleteNode.nodeKey());
            assertThat(edge.declarationRefs())
                .extracting(AutoGrantExplainResp.DeclarationRef::declarationKey)
                .containsExactly("ab2");
        });
    }

    @Test void shouldPreviewConditionChangeWithoutCorruptingBeforeSnapshot() {
        Fixture f = fixture();
        publish(f, dep(f, "ab", "a", "b", "VIEW", "READ"));
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String oldCode = "cond-old-" + tag;
        String newCode = "cond-new-" + tag;
        long condOld = jdbc.queryForObject(
            "INSERT INTO permission_condition(tenant_id,code,name,expression,enabled) VALUES(1,?,?,'true',true) RETURNING id",
            Long.class, oldCode, oldCode);
        long condNew = jdbc.queryForObject(
            "INSERT INTO permission_condition(tenant_id,code,name,expression,enabled) VALUES(1,?,?,'request.hour >= 9',true) RETURNING id",
            Long.class, newCode, newCode);
        // 种子 a:VIEW 绑定条件 C1 → AUTO b:READ/C1（同一预览事务内 view 装载与 prepare 再装载
        // 同语句命中 SESSION 一级缓存返回同一批实例——before 快照不可被计划构建污染）
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grants.applyGrantPlan(1L, new ApplyGrantPlanReq(null, "BASIC_ROLE", f.roleExternal(), grantVersion("BASIC_ROLE", f.roleExternal()),
            new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                new ApplyGrantPlanReq.GrantRecordKey(f.code(), "a", "default", "VIEW",
                    ScopeMode.INSTANCE, oldCode, null, null), null, null)), null, null)));
        long permissionId = manualPermId(f, "a", "VIEW");

        GrantPlanPreviewResp resp = grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(), new ApplyGrantPlanReq.GrantPlan(
                null, List.of(new ApplyGrantPlanReq.UpdateItem(permissionId, null, newCode, null)), null)), null));

        assertThat(resp.driftDetected()).isFalse();
        assertThat(resp.removed()).hasSize(1);
        assertThat(resp.removed().get(0).fact().operationCode()).isEqualTo("READ");
        assertThat(resp.removed().get(0).fact().conditionRef().conditionId()).isEqualTo(condOld);
        assertThat(resp.added()).hasSize(1);
        assertThat(resp.added().get(0).fact().operationCode()).isEqualTo("READ");
        assertThat(resp.added().get(0).fact().conditionRef().conditionId()).isEqualTo(condNew);
    }

    // ========== 夹具与辅助（沿 072 PgIT 同款） ==========

    private record Fixture(String source, String code, int type, long roleId, String roleExternal) {}

    private Fixture fixture() {
        int type = nextType++;
        String code = "AG_" + type;
        String source = "insight-" + UUID.randomUUID();
        String roleExternal = "in-role-" + UUID.randomUUID();
        jdbc.update("INSERT INTO service_config(tenant_id,service_code,name) VALUES(1,?,'insight')", source);
        jdbc.update("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name,managed_mode,sync_source_service) VALUES(1,'resource_type',?,?,'insight','SYNC',?)",
            code, type, source);
        OperationFixtures.insertOperation(jdbc, 1L, type, "VIEW");
        OperationFixtures.insertOperation(jdbc, 1L, type, "READ");
        long roleId = jdbc.queryForObject("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) VALUES(1,6,?,'in role') RETURNING id", Long.class, roleExternal);
        long operatorRoleId = jdbc.queryForObject("SELECT id FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0", Long.class);
        jdbc.update("INSERT INTO user_role(tenant_id,abstract_user_id,target_type,target_id) VALUES (1,100,'ROLE',?) ON CONFLICT DO NOTHING", operatorRoleId);
        for (String operationCode : List.of("VIEW", "READ")) {
            jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,NULL,?,?,true,true,'MANUAL')",
                operatorRoleId, type, OperationFixtures.operationId(jdbc, 1L, type, operationCode));
        }
        Fixture f = new Fixture(source, code, type, roleId, roleExternal);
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

    /** 内联条件定义：表达式带 tag，使不同用例的内联条件规范化哈希互不相同。 */
    private ApplyGrantPlanReq.InlineConditionDef inline(String tag) {
        return new ApplyGrantPlanReq.InlineConditionDef("resource.code != '" + tag + "'");
    }

    private void grantTo(Fixture f, String resourceCode, String operationCode, ApplyGrantPlanReq.InlineConditionDef inlineCondition) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        grants.applyGrantPlan(1L, new ApplyGrantPlanReq(null, "BASIC_ROLE", f.roleExternal(), grantVersion("BASIC_ROLE", f.roleExternal()),
            new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                new ApplyGrantPlanReq.GrantRecordKey(f.code(), resourceCode, "default", operationCode,
                    ScopeMode.INSTANCE, null, inlineCondition, null), null, null)), null, null)));
    }

    private GrantPlanPreviewResp previewRemove(Fixture f, long permissionId) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        return grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, List.of(permissionId))), null));
    }

    /** fixture 后补操作（如 MANAGE）须同步补操作者类型级 ALL 委托源，否则授权传递校验拒绝。 */
    private void grantOperatorTypeAll(Fixture f, String operationCode) {
        Long operatorRoleId = jdbc.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id=1 AND role_type=6 AND external_id='bootstrap-admin' AND delete_flag=0", Long.class);
        jdbc.update("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,operation_permission_id,scope_all,can_grant,grant_source) VALUES (1,?,NULL,?,?,true,true,'MANUAL')",
            operatorRoleId, f.type(), OperationFixtures.operationId(jdbc, 1L, f.type(), operationCode));
    }

    /** 空 plan 纯读预览（授权矩阵生效视图形态，门禁=ROLE:VIEW）。 */
    private GrantPlanPreviewResp previewEmpty(Fixture f) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        return grants.previewGrantPlan(1L, new PreviewGrantPlanReq(
            new GrantPlanPreviewRequest(null, "BASIC_ROLE", f.roleExternal(),
                new ApplyGrantPlanReq.GrantPlan(null, null, null)), null));
    }

    private GrantPlanPreviewResp.EffectiveElement findEffective(GrantPlanPreviewResp resp, boolean scopeAll,
                                                                String resourceCode, String operationCode) {
        return resp.effective().stream()
            .filter(element -> element.scopeAll() == scopeAll
                && java.util.Objects.equals(element.target().resourceCode(), resourceCode)
                && operationCode.equals(element.operationCode()))
            .findFirst().orElseThrow();
    }

    private AutoGrantExplainResp explain(Fixture f, AutoGrantExplainReq.Target target) {
        AccessRequestContext.bind(RequestContext.user(1L, 100L));
        return dependencies.explainAutoGrant(1L, new AutoGrantExplainReq(
            null, "BASIC_ROLE", f.roleExternal(), target, null, null, null));
    }

    private AutoGrantExplainReq.Target target(Fixture f, String resourceCode, String operationCode, Long conditionId) {
        return new AutoGrantExplainReq.Target(f.code(), resourceCode, "default", operationCode, conditionId, null);
    }

    private AutoGrantExplainResp.Node findNode(AutoGrantExplainResp resp, String resourceCode, String operationCode) {
        return resp.nodes().stream()
            .filter(node -> node.fact().resource().resourceCode().equals(resourceCode)
                && operationCode.equals(node.fact().operationCode()))
            .findFirst().orElseThrow();
    }

    private List<String> nodeFacts(AutoGrantExplainResp resp) {
        return resp.nodes().stream()
            .map(node -> node.fact().resource().resourceCode() + ":" + node.fact().operationCode()).toList();
    }

    private List<String> factsOf(List<GrantPlanPreviewResp.FactElement> elements) {
        return elements.stream()
            .map(element -> element.fact().resource().resourceCode() + ":" + element.fact().operationCode()
                + (("INLINE".equals(element.fact().conditionRef().kind())
                    && element.fact().conditionRef().requestItemRef() != null)
                    ? "#" + element.fact().conditionRef().requestItemRef() : ""))
            .toList();
    }

    private long resourceId(Fixture f, String code) {
        return jdbc.queryForObject("SELECT id FROM resource_entity WHERE tenant_id=1 AND resource_type=? AND code=? AND code_type='default' AND delete_flag=0", Long.class, f.type(), code);
    }

    private long manualPermId(Fixture f, String resourceCode, String operationCode) {
        return jdbc.queryForObject("SELECT id FROM role_resource_permission WHERE abstract_role_id=? AND resource_entity_id=? AND operation_permission_id=? AND COALESCE(grant_source,'MANUAL')='MANUAL' AND delete_flag=0", Long.class, f.roleId(), resourceId(f, resourceCode), operationId(f, operationCode));
    }

    /** 操作 ID（T-ACCESS-172：授权行引用 operation_permission.id，按业务键解析）。 */
    private long operationId(Fixture f, String operationCode) {
        return OperationFixtures.operationId(jdbc, 1L, f.type(), operationCode);
    }

    private long conditionRows() {
        return jdbc.queryForObject("SELECT count(*) FROM permission_condition WHERE tenant_id=1 AND delete_flag=0", Long.class);
    }

    private long grantRows(Fixture f) {
        return jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id=1 AND abstract_role_id=? AND delete_flag=0",
            Long.class, f.roleId());
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 目标角色的当前授权版本：提交授权计划时作为期望版本携带（T-ACCESS-171）。 */
    private long grantVersion(String roleTypeCode, String roleExternalId) {
        return roleGrantVersionDomainService.currentVersion(1L,
            grantVersionTypeResolution.resolveRoleId(1L, roleTypeCode, roleExternalId, null));
    }
}
