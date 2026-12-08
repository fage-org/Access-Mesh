package cn.ac.fage.accessmesh.access.characterization;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Golden Fixture 引擎级比对（T-PERM-034「引擎双写消除」收口，2026-08-30 经决策选型）。
 * <p>
 * 权威用例源为前端先行定义的 {@code frontend/src/views/perm/grant/utils/source-chain.fixtures.json}
 * （T-FE-036 注记：后端落地时移植同一用例集比对）。本 PgIT 把每个用例的
 * operations/resources/records 种入真实 PostgreSQL，用运行时权限引擎逐（资源 × 操作）
 * 评估，断言与 fixtures {@code expected.cells} 等价：expected 有 cell → 引擎 allowed、
 * 覆盖列内无 cell → 引擎 denied——验证「前端自算来源链语义 == 运行时引擎语义」。
 * </p>
 * <p>
 * 种子口径：REPORT 未预置、干净种入；DATA 复用预置 type_value=4 并补种 READ/WRITE。
 * </p>
 * <p>
 * T-ACCESS-172 词汇转换（fixtures 仍以位掩码描述，前端授权页随 T-ACCESS-174 迁移）：种入时把
 * operation 的 inheritMask 每个置位转成一条「本操作覆盖独占该位的同类型操作」的蕴含边，把
 * record 的 grantedBits 每个置位转成一条引用对应操作的授权行（组合位按 AUTO_DEP 落多行，
 * 与旧「组合位记录以 AUTO_DEP 落库」口径等价）。期望格不受转换影响。
 * </p>
 */
class GoldenFixturePgIT extends SharedPgItBase {

    private static final Long TENANT = 1L;
    private static final Path FIXTURES_PATH = Path.of(
        "..", "frontend", "src", "views", "perm", "grant", "utils", "source-chain.fixtures.json");

    private static final int USER_TYPE_ADMIN = 3;
    private static final int ROLE_TYPE_BASIC = 6;

    /** 资源实体显式 ID 基数（避开 DDL/运行时种子自增段） */
    private static final long RESOURCE_ID_BASE = 9_600_000L;
    /** 主体/角色显式 ID 基数 */
    private static final long SUBJECT_ID_BASE = 9_610_000L;
    /** 新种资源类型 type_value 基数（避开 DDL 终值分配表） */
    private static final int TYPE_VALUE_BASE = 901;

    @Autowired
    private QueryGate permQueryEngine;
    @Autowired
    private JdbcTemplate jdbc;

    private final ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();
    private int nextTypeValue = TYPE_VALUE_BASE;
    private long nextSubjectId = SUBJECT_ID_BASE;
    /** 类型编码 → type_value（预种阶段写入） */
    private final Map<String, Integer> typeValuesByCode = new HashMap<>();
    /** 类型编码 →（fixtures 位值 → 操作码），授权记录拆行时把 grantedBits 映射到操作 */
    private final Map<String, Map<Long, String>> codeByBit = new HashMap<>();
    /** 已登记的蕴含边（类型值 + 覆盖方 + 被覆盖方）：跨用例共享同一类型/操作时不重复插边 */
    private final java.util.Set<String> impliedEdges = new java.util.HashSet<>();
    /** 已落库的授权行（角色 + 资源 + 操作 + 范围 + 来源）：组合位记录拆行时去重 */
    private final java.util.Set<String> insertedGrants = new java.util.HashSet<>();

    @Test
    @DisplayName("Golden fixtures 5 用例：引擎逐（资源×操作）评估与 expected.cells 等价（组合位/ALL/资源继承/操作继承/两段组合来源）")
    void engineEvaluationShouldMatchGoldenFixtures() throws Exception {
        JsonNode fixtures = objectMapper.readTree(Files.readString(FIXTURES_PATH, StandardCharsets.UTF_8));
        JsonNode cases = fixtures.path("cases");
        assertThat(cases.size()).isEqualTo(5);

        List<String> caseNames = new ArrayList<>();
        cases.forEach(caseNode -> caseNames.add(caseNode.path("name").asText()));
        assertThat(caseNames).containsExactly(
            "combination-bits", "all-scope",
            "resource-inherit", "operation-inherit", "two-segment-chain");

        // 预种全部用例的类型与操作（判定请求内记忆保留首读值——本测试经 jdbc 直插，
        // 中途补种新操作不进入在途请求的既有记忆，必须先预种全部再进入判定；
        // 历史动因 OPERATION_PERMISSIONS_BY_TYPE 缓存首载快照已随 T-PERM-113 退役）
        for (JsonNode caseNode : cases) {
            seedTypesAndOperations(caseNode);
        }

        int index = 0;
        for (JsonNode caseNode : cases) {
            runCase(caseNode, index++);
        }
    }

    private void seedTypesAndOperations(JsonNode caseNode) {
        for (JsonNode operation : caseNode.path("operations")) {
            // 全局操作概念已退役：操作定义必属某类型（fixtures 权威用例集已同步收口）
            String typeCode = operation.path("resourceTypeCode").asText();
            Integer typeValue = ensureResourceType(typeCode);
            typeValuesByCode.put(typeCode, typeValue);
            codeByBit.computeIfAbsent(typeCode, ignored -> new HashMap<>())
                .put(operation.path("binaryBit").asLong(), operation.path("code").asText());
            ensureOperation(typeValue, operation.path("code").asText());
        }
        // inheritMask 词汇 → 蕴含边：掩码中每个置位对应同类型独占该位的操作
        for (JsonNode operation : caseNode.path("operations")) {
            String typeCode = operation.path("resourceTypeCode").asText();
            long inheritMask = operation.path("inheritMask").asLong();
            for (Map.Entry<Long, String> implied : codeByBit.get(typeCode).entrySet()) {
                if ((inheritMask & implied.getKey()) != 0) {
                    ensureImplication(typeValuesByCode.get(typeCode),
                        operation.path("code").asText(), implied.getValue());
                }
            }
        }
    }

    private void ensureImplication(Integer typeValue, String parentCode, String impliedCode) {
        if (impliedEdges.add(typeValue + ":" + parentCode + ">" + impliedCode)) {
            OperationFixtures.imply(jdbc, TENANT, typeValue, parentCode, impliedCode);
        }
    }

    private void runCase(JsonNode caseNode, int index) {
        String caseName = caseNode.path("name").asText();

        // ---- 类型与操作映射：预种阶段已写入实例字段（见类注释）----

        // ---- 资源种入（显式 ID 重映射，parentId 同步重映射）----
        Map<Long, Long> entityIdByFixtureId = new HashMap<>();
        for (JsonNode resource : caseNode.path("resources")) {
            long fixtureId = resource.path("id").asLong();
            long entityId = RESOURCE_ID_BASE + index * 1000 + fixtureId;
            entityIdByFixtureId.put(fixtureId, entityId);
        }
        for (JsonNode resource : caseNode.path("resources")) {
            long fixtureId = resource.path("id").asLong();
            int typeValue = typeValuesByCode.get(resource.path("resourceTypeCode").asText());
            String code = resource.path("code").asText();
            String codeType = resource.path("codeType").asText();
            // uk (tenant, type, code, codeType)：跨用例复用同码资源（rpt:sales 等多用例共用）
            Long existingId = jdbc.query(
                "SELECT id FROM resource_entity WHERE tenant_id = ? AND resource_type = ? "
                    + "AND code = ? AND code_type = ? AND delete_flag = 0",
                (rs, i) -> Long.valueOf(rs.getLong("id")), TENANT, typeValue, code, codeType)
                .stream().findFirst().orElse(null);
            if (existingId != null) {
                entityIdByFixtureId.put(fixtureId, existingId);
                continue;
            }
            jdbc.update(
                "INSERT INTO resource_entity (id, tenant_id, parent_id, resource_type, code, code_type, name, status) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, 1)",
                entityIdByFixtureId.get(fixtureId), TENANT,
                resource.path("parentId").isNull() ? null
                    : entityIdByFixtureId.get(resource.path("parentId").asLong()),
                typeValue, code, codeType, resource.path("name").asText());
        }

        // ---- 主体/角色/绑定 + 权限记录种入 ----
        long subjectId = nextSubjectId++;
        long roleId = insertRoleAndBind(subjectId, caseName);
        for (JsonNode record : caseNode.path("records")) {
            boolean scopeAll = "ALL".equals(record.path("scopeMode").asText());
            long grantedBits = Long.parseLong(record.path("grantedBits").asText());
            Long resourceEntityId = scopeAll || record.path("resourceCode").isNull() ? null
                : resolveEntityId(caseNode, typeValuesByCode, record, entityIdByFixtureId);
            // 组合位记录以 AUTO_DEP 落库：ck_manual_single_operation 约束 MANUAL 必须单位，
            // 组合位属「读取异常/内部来源记录的防御性展示」语义（AUTO_DEP 参与聚合不受限，
            // 引擎评估不区分 grantSource，语义等价）
            boolean singleBit = grantedBits > 0 && (grantedBits & (grantedBits - 1)) == 0;
            // 授权行一行一个操作：grantedBits 每个置位落一条引用该位对应操作的行
            String typeCode = record.path("resourceTypeCode").asText();
            String grantSource = singleBit ? record.path("grantSource").asText() : "AUTO_DEP";
            for (Map.Entry<Long, String> granted : codeByBit.get(typeCode).entrySet()) {
                if ((grantedBits & granted.getKey()) == 0) {
                    continue;
                }
                long operationId = OperationFixtures.operationId(jdbc, TENANT, typeValuesByCode.get(typeCode),
                    granted.getValue());
                // 组合位记录拆行后同一操作可由多条记录同时命中（如 6 与 10 共享 READ）：授权行一行一个操作，
                // 重复命中只落一行（评估结果不依赖重复行）
                if (!insertedGrants.add(roleId + ":" + resourceEntityId + ":" + operationId + ":" + scopeAll + ":"
                    + grantSource)) {
                    continue;
                }
                jdbc.update(
                    "INSERT INTO role_resource_permission "
                        + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, "
                        + "scope_all, grant_source) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    TENANT, roleId, resourceEntityId, operationId,
                    typeValuesByCode.get(typeCode), scopeAll, grantSource);
            }
        }

        // ---- 引擎逐（资源×操作）评估，与 expected.cells 等价比对 ----
        JsonNode expected = caseNode.path("expected");
        List<String[]> expectedCells = new ArrayList<>();
        for (JsonNode cell : expected.path("cells")) {
            expectedCells.add(new String[]{cell.path("row").asText(), cell.path("column").asText()});
        }
        for (JsonNode resource : caseNode.path("resources")) {
            String typeCode = resource.path("resourceTypeCode").asText();
            String code = resource.path("code").asText();
            String codeType = resource.path("codeType").asText();
            String resRow = "RES:" + typeCode + ":" + code + ":" + codeType;
            String allRow = "ALL:" + typeCode;
            for (JsonNode column : expected.path("columns").path(typeCode)) {
                String opCode = column.asText();
                boolean expectedCell = expectedCells.stream().anyMatch(cell ->
                    cell[1].equals(opCode) && (cell[0].equals(resRow) || cell[0].equals(allRow)));
                // fixtures 的 nodeClosure 语义（记录资源覆盖其子孙）= 引擎判定面继承
                // （T-PERM-057 落地后引擎原生闭包：查目标时 {目标}∪同类型祖先链入查询，
                // 「父授权覆盖子」为引擎单点判定语义）——单点判定即为终态断言，
                // 手工 selfAndAncestors 模拟已收敛（engine/implementation.md §3.9）
                boolean actual = permQueryEngine.hasPermissionByEntityId(TENANT, subjectId, typeCode,
                    entityIdByFixtureId.get(resource.path("id").asLong()), opCode);
                assertThat(actual)
                    .as("%s: %s x %s（expected.cells %s 该格）", caseName, resRow, opCode, expectedCell ? "有" : "无")
                    .isEqualTo(expectedCell);
            }
        }
    }

    private Long resolveEntityId(JsonNode caseNode, Map<String, Integer> typeValuesByCode,
                                 JsonNode record, Map<Long, Long> entityIdByFixtureId) {
        String typeCode = record.path("resourceTypeCode").asText();
        String code = record.path("resourceCode").asText();
        String codeType = record.path("codeType").asText();
        for (JsonNode resource : caseNode.path("resources")) {
            if (typeCode.equals(resource.path("resourceTypeCode").asText())
                && code.equals(resource.path("code").asText())
                && codeType.equals(resource.path("codeType").asText())) {
                return entityIdByFixtureId.get(resource.path("id").asLong());
            }
        }
        throw new IllegalStateException("fixture record references unknown resource: " + code);
    }

    private long insertRoleAndBind(long subjectId, String caseName) {
        jdbc.update(
            "INSERT INTO abstract_user (id, tenant_id, user_type, external_id, name, enabled, extra, owner_service_code) "
                + "VALUES (?, ?, ?, ?, ?, true, '{}', NULL)",
            subjectId, TENANT, USER_TYPE_ADMIN, String.valueOf(subjectId), "golden-" + caseName);
        Long roleId = jdbc.queryForObject(
            "INSERT INTO abstract_role (tenant_id, role_type, external_id, name, status, extra) "
                + "VALUES (?, ?, ?, ?, 1, '{}') RETURNING id",
            Long.class, TENANT, ROLE_TYPE_BASIC, "golden-role-" + caseName, "golden-" + caseName);
        jdbc.update(
            "INSERT INTO user_role (tenant_id, abstract_user_id, target_type, target_id) VALUES (?, ?, 'ROLE', ?)",
            TENANT, subjectId, roleId);
        return roleId;
    }

    private Integer ensureResourceType(String typeCode) {
        Long existing = jdbc.query(
            "SELECT type_value FROM type_definition WHERE tenant_id = ? AND type_key = 'resource_type' "
                + "AND type_code = ? AND delete_flag = 0",
            (rs, i) -> rs.getLong("type_value"), TENANT, typeCode).stream().findFirst().orElse(null);
        if (existing != null) {
            return existing.intValue();
        }
        int allocated = nextTypeValue++;
        jdbc.update(
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, is_system, sort_order) "
                + "VALUES (?, 'resource_type', ?, ?, ?, false, 99)",
            TENANT, typeCode, allocated, "golden-" + typeCode);
        return allocated;
    }

    /** 操作按（类型, 编码）幂等种入；预置的同码操作直接复用（位值不再是身份，无「同位异码让位」）。 */
    private void ensureOperation(Integer resourceTypeValue, String code) {
        Long existing = jdbc.query(
            "SELECT id FROM operation_permission WHERE tenant_id = ? AND resource_type = ? AND code = ? AND delete_flag = 0",
            (rs, i) -> Long.valueOf(rs.getLong("id")), TENANT, resourceTypeValue, code)
            .stream().findFirst().orElse(null);
        if (existing != null) {
            return;
        }
        jdbc.update(
            "INSERT INTO operation_permission (tenant_id, resource_type, code, name, delete_flag) "
                + "VALUES (?, ?, ?, ?, 0)",
            TENANT, resourceTypeValue, code, "golden-" + code);
    }
}
