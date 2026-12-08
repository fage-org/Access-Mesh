package cn.ac.fage.accessmesh.access.support;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.regex.Pattern;

/**
 * T-ACCESS-172 夹具：授权行与依赖图以 operation_permission.id 引用操作，操作间覆盖关系以蕴含边表达。
 * <p>
 * 容器测试直插 role_resource_permission / resource_dependency 等行时，一律经本类按业务键
 * （tenant + resource_type + code）解析操作 ID——ID 是库内序列值，随库与并行类变化，禁止写死，
 * 也不得以「同类型第 N 个操作」推断。测试自建类型段的操作用 {@link #insertOperation} 登记，
 * 其覆盖关系经可变参数写成蕴含边（等价于基线种子的「写类操作 → VIEW」口径）。
 * </p>
 */
public final class OperationFixtures {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]*");

    private OperationFixtures() {
    }

    /** 按业务键取有效操作 ID（operation_permission.id）；查无即抛（夹具缺种子属测试错误）。 */
    public static long operationId(JdbcTemplate jdbc, long tenantId, int resourceType, String code) {
        return jdbc.queryForObject("SELECT id FROM operation_permission WHERE tenant_id = ? AND resource_type = ? "
            + "AND code = ? AND delete_flag = 0", Long.class, tenantId, resourceType, code);
    }

    /**
     * 直插一条操作定义并登记其直接覆盖的同类型操作（蕴含边），返回操作 ID。
     * 调用方保证被覆盖操作已存在；本方法绕过写入口的禁环校验，成环夹具须由测试显式构造。
     */
    public static long insertOperation(JdbcTemplate jdbc, long tenantId, int resourceType, String code,
                                       String... impliedCodes) {
        long id = jdbc.queryForObject("INSERT INTO operation_permission (tenant_id, resource_type, code, name, delete_flag) "
            + "VALUES (?, ?, ?, ?, 0) RETURNING id", Long.class, tenantId, resourceType, code, code);
        for (String impliedCode : impliedCodes) {
            imply(jdbc, tenantId, resourceType, code, impliedCode);
        }
        return id;
    }

    /** 直插一条蕴含边：parentCode 指向的操作覆盖 impliedCode 指向的操作（均按业务键解析）。 */
    public static void imply(JdbcTemplate jdbc, long tenantId, int resourceType, String parentCode, String impliedCode) {
        jdbc.update("INSERT INTO operation_implication (tenant_id, resource_type, parent_op_id, implied_op_id) "
                + "VALUES (?, ?, ?, ?)",
            tenantId, resourceType, operationId(jdbc, tenantId, resourceType, parentCode),
            operationId(jdbc, tenantId, resourceType, impliedCode));
    }

    /** 物理删除一条蕴含边（按业务键定位）；边不存在时静默。 */
    public static void unimply(JdbcTemplate jdbc, long tenantId, int resourceType, String parentCode, String impliedCode) {
        jdbc.update("DELETE FROM operation_implication WHERE tenant_id = ? AND resource_type = ? AND parent_op_id = ? "
                + "AND implied_op_id = ?",
            tenantId, resourceType, operationId(jdbc, tenantId, resourceType, parentCode),
            operationId(jdbc, tenantId, resourceType, impliedCode));
    }

    /**
     * 标量子查询：在不能绑定参数的语句位置（触发器函数体、INSERT … SELECT）按业务键解析操作 ID。
     * 入参必须是测试内常量——操作码只接受大写字母/数字/下划线。
     */
    public static String operationIdSql(long tenantId, int resourceType, String code) {
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("operation code must be an upper-case literal: " + code);
        }
        return "(SELECT id FROM operation_permission WHERE tenant_id = " + tenantId + " AND resource_type = " + resourceType
            + " AND code = '" + code + "' AND delete_flag = 0)";
    }

    /**
     * 标量子查询：按资源类型编码 + 操作编码解析操作 ID（语句里只有类型编码可用的场景）。
     * 入参必须是测试内常量——类型编码与操作码只接受大写字母/数字/下划线。
     */
    public static String operationIdByTypeCodeSql(long tenantId, String typeCode, String code) {
        if (!CODE.matcher(typeCode).matches()) {
            throw new IllegalArgumentException("resource type code must be an upper-case literal: " + typeCode);
        }
        operationIdSql(tenantId, 0, code);
        return "(SELECT op.id FROM operation_permission op JOIN type_definition td"
            + " ON td.tenant_id = op.tenant_id AND td.type_key = 'resource_type' AND td.type_value = op.resource_type"
            + " AND td.delete_flag = 0 WHERE op.tenant_id = " + tenantId + " AND td.type_code = '" + typeCode + "'"
            + " AND op.code = '" + code + "' AND op.delete_flag = 0)";
    }
}
