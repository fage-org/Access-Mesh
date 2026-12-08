package cn.ac.fage.accessmesh.access.characterization;

import cn.ac.fage.accessmesh.access.engine.query.QueryEvidenceCapture;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.engine.service.PermissionCheckAppService;
import cn.ac.fage.accessmesh.access.engine.service.PermissionViewAppService;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.perm.common.dto.req.AuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.BatchAuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.UserEffectivePermissionCodesReq;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
/**
 * 078 校准物化结果的引擎消费契约；直接装配候选结果，不冒充 072 推导/撤销实现。
 * <p>
 * T-PERM-092 起驱动面全部为生产消费面：check/batchCheck 经
 * {@code PermissionCheckAppService}（/auth/check 契约入口）、视图经
 * {@code PermissionViewAppService}（GRANT_LIST＋EVALUATE/ENFORCE）。
 * </p>
 * <p>
 * T-ACCESS-172 起操作以 operation_permission.id 引用，操作间覆盖关系以蕴含边（DAG）表达：
 * 本类的 {@code operation(code, impliedCodes...)} 夹具按该口径登记操作与覆盖边。
 * </p>
 */
class AutoGrantEngineContractPgIT extends SharedPgItBase {
    private static final long TENANT = 1L;
    /** type_definition 终值分配表（schema 头部）：role_type BASIC_ROLE=6。 */
    private static final int ROLE_TYPE_BASIC_ROLE = 6;
    /** type_definition 终值分配表（schema 头部）：user_type USER=1。 */
    private static final int USER_TYPE_USER = 1;
    /**
     * 动态建型 type_value 起始段位：910 远高于种子 resource_type 终值（最大 29，见 schema
     * 头部分配表）与管理面自动分配段（全量行 max+1 顺延），避免与 bootstrap 种子及其他
     * 测试类动态建型撞 tenant+type_key+type_value 唯一约束。
     */
    private static final int CUSTOM_TYPE_VALUE_BASE = 910;
    private static final String TYPE_CODE_PREFIX = "AUTO_TEST_";
    private static int nextType = CUSTOM_TYPE_VALUE_BASE;

    @Autowired private PermissionCheckAppService appService;
    @Autowired private PermissionViewAppService viewAppService;
    @Autowired private JdbcTemplate jdbc;
    /** 执行一段判定并返回其输出的 CONFLICT_DETECTED 证据行（证据不落库，T-ACCESS-164）。 */
    private static java.util.List<String> evidenceOf(Runnable judgement) {
        try (var logs = QueryEvidenceCapture.open()) {
            judgement.run();
            return logs.linesStartingWith("CONFLICT_DETECTED");
        }
    }

    @Test
    void shouldKeepConditionsSpecificToEachCanonicalOperation() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        long export = operation(f, "EXPORT");
        long denied = condition(false);
        grant(f, view, null, "AUTO_DEP");
        grant(f, export, denied, "AUTO_DEP");
        assertThat(check(f, "VIEW")).isTrue();
        assertThat(check(f, "EXPORT")).isFalse();
        assertThat(batch(f, "VIEW", "EXPORT")).containsExactly(true, false);
    }

    @Test
    void shouldKeepOrVariantsAndManualPermission_whenUnconditionalAutoFactIsRemoved() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        long falseCondition = condition(false);
        long trueCondition = condition(true);
        long unconditional = grant(f, view, null, "AUTO_DEP");
        long falseFact = grant(f, view, falseCondition, "AUTO_DEP");
        long trueFact = grant(f, view, trueCondition, "AUTO_DEP");
        assertThat(check(f, "VIEW")).isTrue();
        removeFact(unconditional);
        assertThat(check(f, "VIEW")).as("无条件行移除后仍按条件变体 OR 判定").isTrue();
        removeFact(trueFact);
        assertThat(check(f, "VIEW")).as("仅剩不满足条件的自动事实").isFalse();
        long manual = grant(f, view, null, "MANUAL");
        assertThat(check(f, "VIEW")).isTrue();
        removeFact(falseFact);
        assertThat(check(f, "VIEW")).as("独立 MANUAL 不依赖 AUTO_DEP 行").isTrue();
        assertThat(jdbc.queryForObject("SELECT delete_flag FROM role_resource_permission WHERE id=?",
                Long.class, manual)).isZero();
    }

    @Test
    void shouldApplyMutexToEachEntryPointCollection_withoutCompressingCoveredFacts() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        long update = operation(f, "UPDATE", "VIEW");
        grant(f, view, null, "AUTO_DEP");
        grant(f, update, null, "AUTO_DEP");
        jdbc.update("""
                INSERT INTO permission_conflict_rule(tenant_id,conflict_type,first_operation_permission_id,second_operation_permission_id)
                VALUES (?,'PERM_MUTEX',?,?)
                """, TENANT, view, update);
        // VIEW 判定收集 VIEW 与覆盖它的 UPDATE；UPDATE 判定只收集 UPDATE。三个入口各一条证据行
        // （证据不落库，T-ACCESS-164：按 CONFLICT_DETECTED WARN 日志行计）。
        assertThat(evidenceOf(() -> {
            assertThat(check(f, "VIEW")).isFalse();
            assertThat(check(f, "UPDATE")).isTrue();
        })).hasSize(1);
        assertThat(evidenceOf(() -> assertThat(batch(f, "VIEW", "UPDATE")).containsExactly(false, true))).hasSize(1);
        assertThat(evidenceOf(() -> assertThat(viewAppService.getEffectiveResourceAccess(TENANT, viewReq(f)).instanceIdsByType())
            .as("视图面 GRANT_LIST＋ENFORCE：互斥两端同场双丢，无实例事实")
            .isEmpty())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE abstract_role_id=? AND delete_flag=0",
                Integer.class, f.role())).as("互斥不改变已保留的物化事实").isEqualTo(2);
    }

    @Test
    void shouldKeepDistinctConditionIdentities_whenExpressionsAreEqual() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        long first = grant(f, view, condition(true), "AUTO_DEP");
        long second = grant(f, view, condition(true), "AUTO_DEP");
        assertThat(checkResp(f, "VIEW").matchedPermissionIds())
            .containsExactlyInAnyOrder(first, second);
    }

    @Test
    void shouldInferTransitiveOperationCoverageAlongImplicationDag() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        operation(f, "UPDATE", "VIEW");
        long export = operation(f, "EXPORT", "UPDATE");
        long exportFact = grant(f, export, null, "AUTO_DEP");
        // DAG 传递覆盖（T-ACCESS-172）：EXPORT → UPDATE → VIEW，仅持 EXPORT 事实即覆盖三个操作。
        // 旧位掩码实现不做传递推导（(false, true, true)）——首元素断言在旧实现下必红
        assertThat(batch(f, "VIEW", "UPDATE", "EXPORT")).containsExactly(true, true, true);
        // 独立 VIEW 事实必须保留，不能因 EXPORT 传递覆盖 VIEW 将其压缩
        long viewFact = grant(f, view, null, "AUTO_DEP");
        assertThat(checkResp(f, "VIEW").matchedPermissionIds()).containsExactlyInAnyOrder(viewFact, exportFact);
    }

    @Test
    void shouldNotCoverAlongReversedImplicationDirection() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        operation(f, "UPDATE", "VIEW");
        grant(f, view, null, "AUTO_DEP");
        // 蕴含边有方向：VIEW 不覆盖覆盖它的 UPDATE
        assertThat(batch(f, "VIEW", "UPDATE")).containsExactly(true, false);
    }

    /** 蕴含边互相成环属离线改库造成的脏数据（写入口禁环）：引擎判定须确定且不死循环。 */
    @Test
    void shouldStayDeterministicOnCyclicImplicationData() {
        Fixture f = fixture();
        long view = operation(f, "VIEW");
        long update = operation(f, "UPDATE", "VIEW");
        jdbc.update("INSERT INTO operation_implication (tenant_id, resource_type, parent_op_id, implied_op_id) VALUES (?,?,?,?)",
                TENANT, f.type(), view, update);
        long viewFact = grant(f, view, null, "AUTO_DEP");
        long updateFact = grant(f, update, null, "AUTO_DEP");
        assertThat(batch(f, "VIEW", "UPDATE")).containsExactly(true, true);
        assertThat(checkResp(f, "VIEW").matchedPermissionIds())
            .containsExactlyInAnyOrder(viewFact, updateFact);
    }

    /** check 服务面（/auth/check 契约入口）。 */
    private cn.ac.fage.accessmesh.access.engine.dto.AuthCheckResp checkResp(Fixture f, String operation) {
        return appService.check(TENANT, new AuthCheckReq(
            "USER", f.userExternalId(), f.typeCode(), "target", operation,
            null, null, null, null, null, null, null, Map.of()));
    }

    private boolean check(Fixture f, String operation) {
        return checkResp(f, operation).allowed();
    }

    private List<Boolean> batch(Fixture f, String... operations) {
        List<BatchAuthCheckReq.AuthCheckItem> items = List.of(operations).stream()
            .map(op -> new BatchAuthCheckReq.AuthCheckItem(f.typeCode(), "target", op, null, null, null))
            .toList();
        return appService.batchCheck(TENANT, new BatchAuthCheckReq(
            "USER", f.userExternalId(), items, null, null, null, null, Map.of()))
            .items().stream().map(cn.ac.fage.accessmesh.access.engine.dto.BatchAuthCheckResp.AuthCheckItemResult::allowed)
            .toList();
    }

    private static UserEffectivePermissionCodesReq viewReq(Fixture f) {
        return new UserEffectivePermissionCodesReq("USER", f.userExternalId(), List.of(f.typeCode()));
    }

    private Fixture fixture() {
        int type = nextType++;
        String key = UUID.randomUUID().toString();
        String typeCode = TYPE_CODE_PREFIX + type;
        jdbc.update("INSERT INTO type_definition(tenant_id,type_key,type_code,type_value,name) VALUES (?,'resource_type',?,?,'auto test')",
                TENANT, typeCode, type);
        long role = jdbc.queryForObject("INSERT INTO abstract_role(tenant_id,role_type,external_id,name) VALUES (?,?,?,'auto role') RETURNING id",
                Long.class, TENANT, ROLE_TYPE_BASIC_ROLE, key);
        long user = jdbc.queryForObject("INSERT INTO abstract_user(tenant_id,user_type,external_id,name) VALUES (?,?,?,'auto user') RETURNING id",
                Long.class, TENANT, USER_TYPE_USER, key);
        jdbc.update("INSERT INTO user_role(tenant_id,abstract_user_id,target_type,target_id) VALUES (?,?,'ROLE',?)", TENANT, user, role);
        long resource = jdbc.queryForObject("INSERT INTO resource_entity(tenant_id,resource_type,code,code_type,name) VALUES (?,?,'target','default','target') RETURNING id",
                Long.class, TENANT, type);
        return new Fixture(type, typeCode, role, user, resource, key);
    }

    /** 登记操作及其直接覆盖的同类型操作（蕴含边），返回操作 ID。 */
    private long operation(Fixture f, String code, String... impliedCodes) {
        return OperationFixtures.insertOperation(jdbc, TENANT, f.type(), code, impliedCodes);
    }

    private long condition(boolean satisfied) {
        String rules = satisfied ? "{\"logic\":\"AND\",\"items\":[]}"
                : "{\"logic\":\"AND\",\"items\":[{\"type\":\"DATE_RANGE\",\"params\":{\"start\":\"2000-01-01\",\"end\":\"2001-01-01\"}}]}";
        return jdbc.queryForObject("INSERT INTO permission_condition(tenant_id,code,name,condition_rules,enabled,source) VALUES (?,?,'condition',?,true,'MANAGED') RETURNING id",
                Long.class, TENANT, UUID.randomUUID().toString(), rules);
    }

    private long grant(Fixture f, long operationId, Long condition, String source) {
        return jdbc.queryForObject("""
                INSERT INTO role_resource_permission(tenant_id,abstract_role_id,resource_entity_id,resource_type,
                operation_permission_id,condition_id,scope_all,can_grant,depend_on,grant_source)
                VALUES (?,?,?,?,?,?,false,false,NULL,?) RETURNING id
                """, Long.class, TENANT, f.role(), f.resource(), f.type(), operationId, condition, source);
    }

    private void removeFact(long id) {
        jdbc.update("UPDATE role_resource_permission SET delete_flag=id,deleted_at=now() WHERE id=?", id);
    }

    private record Fixture(int type, String typeCode, long role, long user, long resource, String userExternalId) {}
}
