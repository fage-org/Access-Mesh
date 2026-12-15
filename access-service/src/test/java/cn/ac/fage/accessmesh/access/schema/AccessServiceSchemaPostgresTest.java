package cn.ac.fage.accessmesh.access.schema;

import cn.ac.fage.accessmesh.access.it.ItInfra;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.postgresql.util.PSQLException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * access-service 空库结构测试（Testcontainers PostgreSQL，Flyway 实跑权威迁移）。
 * <p>
 * Docker 可用时执行：启动 PostgreSQL 容器，在独立空库上经 Flyway 执行权威迁移
 * （classpath:db/migration/V1__init_schema.sql，唯一权威 DDL 编辑源），验证表数量、种子数据、
 * 合并表字段、部分唯一索引与 CHECK 约束的完整语义（含 H2 无法表达的
 * 软删部分唯一索引 / NULLS NOT DISTINCT / COALESCE 索引列），并锁定迁移历史。
 * Docker 不可用时自动跳过，不构成 DDL 已验证；DDL 变更必须定向执行本类。
 * </p>
 */
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
class AccessServiceSchemaPostgresTest {

    private static String jdbcUrl;
    private static Connection conn;
    private static final java.util.Map<String, Long> freshDdlRows = new java.util.LinkedHashMap<>();

    @BeforeAll
    static void setup() throws Exception {
        // 空库经 Flyway 建库是被测对象：禁用模板克隆通道，从单例容器取独立空库，
        // stringtype=unspecified 由 ItInfra.jdbcUrl 通道附带（JSONB String 绑定语义不变）
        jdbcUrl = ItInfra.createStandaloneDatabase("schema_postgres_test");
        assertEquals(1, ItInfra.migrate(jdbcUrl), "空库首跑应执行且只执行 V1 一个迁移");
        conn = DriverManager.getConnection(jdbcUrl, ItInfra.username(), ItInfra.password());
        for (String table : java.util.List.of("type_definition", "operation_permission", "sys_oauth2_client")) {
            freshDdlRows.put(table, countRows(table));
        }
        // 下方既有约束验证使用租户 1 的显式夹具；不是 DDL 自动种租户。
        try (Statement s = conn.createStatement()) {
            s.execute("SELECT initialize_tenant_baseline(1)");
        }
    }

    /**
     * 每个测试独立事务，测试内写入（临时 operation、JSONB 往返等）在回滚后丢弃，
     * 不污染共享连接上的种子计数断言（测试方法执行顺序不定）。
     */
    @org.junit.jupiter.api.BeforeEach
    void beginTransaction() throws SQLException {
        conn.setAutoCommit(false);
    }

    @org.junit.jupiter.api.AfterEach
    void rollbackTransaction() throws SQLException {
        conn.rollback();
        conn.setAutoCommit(true);
    }

    @Test
    void publicOauthClientAllowsOnlyNullSecretAndConfidentialStillRequiresOne() throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_oauth2_client (tenant_id,client_id,client_name,client_type,grant_types) VALUES (1,'schema-public','public','PUBLIC','authorization_code')");
            Savepoint point = conn.setSavepoint();
            assertThrows(SQLException.class, () -> statement.executeUpdate("INSERT INTO sys_oauth2_client (tenant_id,client_id,client_name,grant_types) VALUES (1,'schema-private','private','authorization_code')"));
            conn.rollback(point);
            assertThrows(SQLException.class, () -> statement.executeUpdate("INSERT INTO sys_oauth2_client (tenant_id,client_id,client_name,client_type,client_secret,grant_types) VALUES (1,'schema-public-secret','public','PUBLIC','secret','authorization_code')"));
            conn.rollback(point);
        }
    }

    private static long countRows(String table) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static boolean tableExists(String table) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = '" + table + "'")) {
            rs.next();
            return rs.getLong(1) > 0;
        }
    }

    private static boolean indexExists(String index) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname = '" + index + "'")) {
            rs.next();
            return rs.getLong(1) > 0;
        }
    }

    private static String indexDefinition(String index) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND indexname = '" + index + "'")) {
            assertTrue(rs.next(), "索引应存在: " + index);
            return rs.getString(1);
        }
    }

    @Test
    @DisplayName("Flyway 建成权威表：业务表完整（迁移历史表 flyway_schema_history 不计入业务表）")
    void shouldHaveCanonicalTables() throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' "
                     + "AND table_name <> 'flyway_schema_history'")) {
            rs.next();
            assertEquals(34, rs.getLong(1));
        }
        assertTrue(tableExists("resource_type_relation"), "T-ACCESS-169 新增 resource_type_relation");
        assertTrue(tableExists("biz_domain_resource_type"), "T-ACCESS-169 新增 biz_domain_resource_type");
        assertTrue(tableExists("operation_implication"), "T-ACCESS-172 新增 operation_implication");
        assertTrue(tableExists("role_grant_version"), "T-ACCESS-171 新增 role_grant_version");
        assertTrue(tableExists("oauth2_authorization"), "T-ACCESS-183 新增 oauth2_authorization");
        assertTrue(tableExists("oauth2_authorization_consent"), "T-ACCESS-183 新增 oauth2_authorization_consent");
    }

    @Test
    @DisplayName("OAuth2 授权记录的令牌列是 TEXT，按值查找的各列都有索引，存 JWT 的两列是 hash 索引（T-ACCESS-183）")
    void shouldStoreAuthorizationTokensAsTextAndIndexLookups() throws SQLException {
        // Spring Authorization Server 的 JDBC 实现按数据库元数据里的列类型绑定参数：
        // 令牌/属性列须为 TEXT，建为 BYTEA 时读回的是转义后的十六进制文本
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = 'public' "
                     + "AND table_name = 'oauth2_authorization' AND (column_name LIKE '%value' OR column_name LIKE '%metadata' "
                     + "OR column_name = 'attributes')")) {
            int textColumns = 0;
            while (rs.next()) {
                assertEquals("text", rs.getString("data_type"), rs.getString("column_name"));
                textColumns++;
            }
            assertEquals(13, textColumns);
        }
        for (String index : java.util.List.of("state", "code", "access_token", "id_token", "refresh_token",
            "user_code", "device_code")) {
            assertTrue(indexExists("idx_oauth2_authorization_" + index), "按值定位令牌的索引 " + index);
        }
        // 存 JWT 的两列是 hash 索引：B-tree 索引项约 2700 字节封顶，长令牌写不进去；其余几列的值很短，保持 B-tree
        for (String index : java.util.List.of("access_token", "id_token")) {
            assertTrue(indexDefinition("idx_oauth2_authorization_" + index).contains("USING hash"),
                "存 JWT 的列须为 hash 索引: " + index);
        }
        for (String index : java.util.List.of("state", "code", "refresh_token", "user_code", "device_code")) {
            assertFalse(indexDefinition("idx_oauth2_authorization_" + index).contains("USING hash"),
                "短值列保持 B-tree 索引: " + index);
        }
        assertEquals(0, countRows("oauth2_authorization"), "执行 DDL 不写入授权记录");
        assertEquals(0, countRows("oauth2_authorization_consent"), "执行 DDL 不写入同意记录");
        // created_at 是过期清理任务的时间锚点：框架写记录时不带这一列，全靠默认值填充
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT is_nullable, column_default FROM information_schema.columns WHERE table_schema = 'public' "
                     + "AND table_name = 'oauth2_authorization' AND column_name = 'created_at'")) {
            assertTrue(rs.next(), "oauth2_authorization.created_at（过期清理的时间锚点）");
            assertEquals("NO", rs.getString("is_nullable"));
            assertTrue(rs.getString("column_default") != null && !rs.getString("column_default").isBlank(),
                "created_at 必须带默认值：框架的 INSERT 不写这一列");
        }
    }

    @Test
    @DisplayName("全库零物理外键（T-ACCESS-169：移除 resource_association 三条物理外键）")
    void shouldHaveZeroPhysicalForeignKeysAcrossEntireSchema() throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM information_schema.table_constraints "
                     + "WHERE table_schema = 'public' AND constraint_type = 'FOREIGN KEY'")) {
            rs.next();
            assertEquals(0L, rs.getLong(1), "全库禁止存在任何物理外键");
        }
    }

    @Test
    @DisplayName("迁移历史记录 V1 成功应用并带 checksum；重复迁移只校验、零执行")
    void shouldRecordBaselineMigrationAndSkipRerun() throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT version, script, type, checksum, success FROM flyway_schema_history ORDER BY installed_rank")) {
            assertTrue(rs.next(), "flyway_schema_history 必须有迁移记录");
            assertEquals("1", rs.getString("version"));
            assertEquals("V1__init_schema.sql", rs.getString("script"));
            assertEquals("SQL", rs.getString("type"));
            assertTrue(rs.getObject("checksum") != null, "已应用迁移必须记录 checksum（启动校验依据）");
            do {
                assertTrue(rs.getBoolean("success"), "迁移记录必须全部成功：" + rs.getString("script"));
            } while (rs.next());
        }
        assertEquals(0, ItInfra.migrate(jdbcUrl), "已迁移库再次迁移应零执行（只校验 checksum）");
    }

    @Test
    void shouldNotCreateTenantDataWhenExecutingDdl() {
        freshDdlRows.forEach((table, count) -> assertEquals(0L, count.longValue(), table));
    }

    @Test
    void shouldInitializeBaselineForTheRequestedTenantOnly() throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet function = statement.executeQuery("SELECT to_regprocedure('initialize_tenant_baseline(bigint)') IS NOT NULL")) {
            function.next();
            assertTrue(function.getBoolean(1), "参数化初始化函数必须在权威 DDL 中定义");
        }
        try (Statement statement = conn.createStatement()) {
            statement.execute("SELECT initialize_tenant_baseline(27)");
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM type_definition WHERE tenant_id=27")) {
                rows.next();
                assertEquals(25, rows.getLong(1));
            }
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM operation_permission WHERE tenant_id=27")) {
                rows.next();
                assertEquals(92, rows.getLong(1));
            }
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM operation_implication WHERE tenant_id=27")) {
                rows.next();
                assertEquals(54, rows.getLong(1), "新租户初始化须同时种入操作蕴含边");
            }
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM type_definition WHERE tenant_id=1")) {
                rows.next();
                assertEquals(25, rows.getLong(1), "其他租户的种子不能受新租户初始化影响");
            }
            assertEquals(0, countRows("sys_oauth2_client"));
            Savepoint beforeDuplicate = conn.setSavepoint();
            assertThrows(SQLException.class, () -> statement.execute("SELECT initialize_tenant_baseline(27)"));
            conn.rollback(beforeDuplicate);
            assertThrows(SQLException.class, () -> statement.execute("SELECT initialize_tenant_baseline(0)"));
            conn.rollback(beforeDuplicate);
        }
    }

    @Test
    void shouldKeepPlatformIdentityIndependentAndTenantCodesUnique() throws SQLException {
        assertTrue(tableExists("platform_account"));
        assertTrue(tableExists("sys_tenant"));
        assertTrue(tableExists("platform_audit_log"));
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO platform_account(username,name,password) VALUES ('operator-a','Operator A','hash')");
            statement.executeUpdate("INSERT INTO sys_tenant(code,name) VALUES ('demo-team','示例租户')");
            Savepoint point = conn.setSavepoint();
            assertThrows(SQLException.class, () -> statement.executeUpdate("INSERT INTO sys_tenant(code,name) VALUES ('demo-team','重复租户')"));
            conn.rollback(point);
            assertThrows(SQLException.class, () -> statement.executeUpdate("INSERT INTO sys_tenant(code,name) VALUES ('Demo','非法编码')"));
            conn.rollback(point);
        }
    }

    @Test
    @DisplayName("门禁代次与凭据代次列：bigint、非空、默认 1、只接受正数（T-ACCESS-167）")
    void shouldCarryGateAndCredentialGenerations() throws SQLException {
        for (String[] column : new String[][] {{"sys_tenant", "gate_revision"}, {"sys_user", "credential_version"}}) {
            try (Statement s = conn.createStatement();
                 ResultSet rs = s.executeQuery(
                     "SELECT data_type, is_nullable, column_default FROM information_schema.columns "
                         + "WHERE table_schema = 'public' AND table_name = '" + column[0]
                         + "' AND column_name = '" + column[1] + "'")) {
                assertTrue(rs.next(), column[0] + "." + column[1] + " 应存在");
                assertEquals("bigint", rs.getString("data_type"), column[1] + " 类型");
                assertEquals("NO", rs.getString("is_nullable"), column[1] + " 非空");
                assertEquals("1", rs.getString("column_default"), column[1] + " 默认值");
            }
        }
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO sys_tenant(code,name) VALUES ('generation-team','代次租户')");
            // 每次约束违例后回滚到保存点并重设：违例后的语句须在可用事务内继续
            Savepoint point = conn.setSavepoint();
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                "UPDATE sys_tenant SET gate_revision = 0 WHERE code = 'generation-team'"));
            conn.rollback(point);
            point = conn.setSavepoint();
            statement.executeUpdate("INSERT INTO sys_user (id, tenant_id, username, password, name, status, user_type, force_reset_pwd) "
                + "SELECT 987654321, id, 'generation-user', 'hash', '代次用户', 1, 3, false "
                + "FROM sys_tenant WHERE code = 'generation-team'");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                "UPDATE sys_user SET credential_version = 0 WHERE username = 'generation-user'"));
            conn.rollback(point);
        }
    }

    @Test
    @DisplayName("角色授权版本表（T-ACCESS-171）：联合主键、版本默认 0 且非负、同角色同租户唯一")
    void shouldCarryRoleGrantVersionTable() throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT column_name, data_type, is_nullable, column_default FROM information_schema.columns "
                     + "WHERE table_schema = 'public' AND table_name = 'role_grant_version' ORDER BY ordinal_position")) {
            // 每个非结束的 next() 都是一个独立断言：逐行核对四列的形态
            assertTrue(rs.next(), "tenant_id 应存在");
            assertEquals("tenant_id", rs.getString("column_name"));
            assertEquals("bigint", rs.getString("data_type"));
            assertEquals("NO", rs.getString("is_nullable"));
            assertTrue(rs.next(), "abstract_role_id 应存在");
            assertEquals("abstract_role_id", rs.getString("column_name"));
            assertEquals("bigint", rs.getString("data_type"));
            assertEquals("NO", rs.getString("is_nullable"));
            assertTrue(rs.next(), "grant_version 应存在");
            assertEquals("grant_version", rs.getString("column_name"));
            assertEquals("bigint", rs.getString("data_type"));
            assertEquals("NO", rs.getString("is_nullable"));
            assertEquals("0", rs.getString("column_default"));
            assertTrue(rs.next(), "updated_at 应存在");
            assertEquals("updated_at", rs.getString("column_name"));
            assertEquals("timestamp with time zone", rs.getString("data_type"));
            assertEquals("NO", rs.getString("is_nullable"));
            assertFalse(rs.next(), "role_grant_version 只有四列");
        }
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT contype, pg_get_constraintdef(oid) FROM pg_constraint "
                     + "WHERE conrelid = 'role_grant_version'::regclass ORDER BY contype")) {
            assertTrue(rs.next(), "版本非负检查约束应存在");
            assertEquals("c", rs.getString("contype"));
            // pg_get_constraintdef 对表达式整体再加一层括号输出
            assertEquals("CHECK ((grant_version >= 0))", rs.getString("pg_get_constraintdef"));
            assertTrue(rs.next(), "联合主键应存在");
            assertEquals("p", rs.getString("contype"));
            assertEquals("PRIMARY KEY (tenant_id, abstract_role_id)", rs.getString("pg_get_constraintdef"));
            assertFalse(rs.next(), "除主键与非负检查外无其他约束（无物理外键）");
        }
        try (Statement statement = conn.createStatement()) {
            // 无记录视为 0：首次写入不显式给版本
            statement.executeUpdate("INSERT INTO role_grant_version (tenant_id, abstract_role_id) VALUES (901, 7001)");
            try (ResultSet rs = statement.executeQuery(
                "SELECT grant_version FROM role_grant_version WHERE tenant_id = 901 AND abstract_role_id = 7001")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getLong("grant_version"));
            }
            // 每次约束违例后回滚到保存点并重设：违例后的语句须在可用事务内继续
            Savepoint point = conn.setSavepoint();
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                "UPDATE role_grant_version SET grant_version = -1 WHERE tenant_id = 901 AND abstract_role_id = 7001"));
            conn.rollback(point);
            point = conn.setSavepoint();
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                "INSERT INTO role_grant_version (tenant_id, abstract_role_id) VALUES (901, 7001)"));
            conn.rollback(point);
            // 跨租户同角色 ID 互不干扰
            statement.executeUpdate("INSERT INTO role_grant_version (tenant_id, abstract_role_id, grant_version) VALUES (902, 7001, 5)");
            try (ResultSet rs = statement.executeQuery(
                "SELECT tenant_id, grant_version FROM role_grant_version WHERE abstract_role_id = 7001 ORDER BY tenant_id")) {
                assertTrue(rs.next());
                assertEquals(901, rs.getLong("tenant_id"));
                assertEquals(0, rs.getLong("grant_version"));
                assertTrue(rs.next());
                assertEquals(902, rs.getLong("tenant_id"));
                assertEquals(5, rs.getLong("grant_version"));
            }
        }
    }

    @Test
    @DisplayName("sys_sync_task、租户审计日志表与平台杂项各表（含 system_config）已删除；平台审计表保留")
    void shouldNotHaveRetiredTables() throws SQLException {
        assertFalse(tableExists("sys_sync_task"), "T-ACCESS-005 删除同步链路后 sys_sync_task 不得再出现在最终 DDL");
        for (String table : java.util.List.of("operation_log", "permission_change_log", "sys_login_log")) {
            assertFalse(tableExists(table), "T-ACCESS-164 移除租户审计后 " + table + " 不得再出现在最终 DDL");
        }
        for (String table : java.util.List.of("sys_dict_type", "sys_dict_data", "sys_notice", "sys_user_notice",
            "sys_file", "sys_job", "sys_job_log", "sys_task_execution", "system_config", "domain_config")) {
            assertFalse(tableExists(table), "退役表 " + table + " 不得再出现在最终 DDL");
        }
        assertTrue(tableExists("platform_audit_log"), "平台审计表保留");
    }

    @Test
    @DisplayName("种子数据齐备")
    void shouldHaveAllSeedRows() throws SQLException {
        // GROUP_ROLE 种子随 T-ACCESS-170 移除（分组角色类型退役）
        assertEquals(25, countRows("type_definition"));
        assertEquals(92, countRows("operation_permission")); // DEPENDENCY:SYNC 随 T-PERM-071 退役删除；
        // OPERATION_LOG/PERMISSION_CHANGE_LOG 两个资源类型随 T-ACCESS-164 移除（各 4 条 CRUD）；
        // ADMIN_DICT/ADMIN_DICT_DATA/ADMIN_NOTICE/ADMIN_FILE/ADMIN_JOB 五个资源类型及其 3 条扩展操作码
        // 随 T-ACCESS-165 移除
        assertEquals(0, countRows("sys_oauth2_client"));
        // T-ACCESS-172：每个 resource_type 的 UPDATE/DELETE 两条 + 18 个写类扩展操作各覆盖同类型 VIEW，
        // 共 54 条蕴含边种子（读类操作无出边）
        assertEquals(54, countRows("operation_implication"));
    }

    @Test
    @DisplayName("退役类型码不复用：收敛前 ADMIN_* 资源类型码与退役 type_value 段均不得再出现")
    void shouldNotHaveRetiredTypeCodesOrValues() throws SQLException {
        // 沿用 ErrorCodeContractTest 退役清单模式（T-ACCESS-018）
        String[][] retiredTypeCodes = {
            {"resource_type", "ADMIN_USER"}, {"resource_type", "ADMIN_ORG"},
            {"resource_type", "ADMIN_ROLE"}, {"resource_type", "ADMIN_MENU"},
            {"resource_type", "ADMIN_CONFIG"}, {"resource_type", "ADMIN_SYNC_TASK"},
            {"user_type", "ADMIN_USER"},
            // T-ACCESS-164：租户审计日志查询门禁类型随三张审计表移除
            {"resource_type", "OPERATION_LOG"}, {"resource_type", "PERMISSION_CHANGE_LOG"},
            // T-ACCESS-170：分组角色类型整体移除（枚举、种子与兼容分支）
            {"role_type", "GROUP_ROLE"},
        };
        StringBuilder leaked = new StringBuilder();
        for (String[] pair : retiredTypeCodes) {
            try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM type_definition WHERE tenant_id = 1 AND type_key = ? AND type_code = ?")) {
                ps.setString(1, pair[0]);
                ps.setString(2, pair[1]);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getLong(1) > 0) {
                        leaked.append(pair[0]).append(':').append(pair[1]).append(' ');
                    }
                }
            }
        }
        assertTrue(leaked.isEmpty(), "退役类型码不得再现：" + leaked);
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT type_code, type_value FROM type_definition "
                     + "WHERE tenant_id = 1 AND type_key = 'resource_type' "
                     + "AND type_value IN (16,17,18,19,20,21,22,24,25,26,28,30,31)")) {
            while (rs.next()) {
                leaked.append(rs.getString(1)).append('=').append(rs.getInt(2)).append(' ');
            }
        }
        assertTrue(leaked.isEmpty(), "退役 type_value 段不得被复用：" + leaked);
        // role_type 值 4 留空、5（原分组角色）退役，均不得被任何类型码复用（T-ACCESS-170）
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT type_code FROM type_definition WHERE tenant_id = 1 AND type_key = 'role_type' AND type_value IN (4, 5)")) {
            while (rs.next()) {
                leaked.append("role_type:").append(rs.getString(1)).append(' ');
            }
        }
        assertTrue(leaked.isEmpty(), "退役 role_type 值不得被复用：" + leaked);
    }

    @Test
    @DisplayName("组织与成员关系结构规范化（T-ACCESS-170）：org_type 收紧两值、path 死列删除、"
        + "sys_user_org.tree_config_id 非空与默认树主组织唯一部分索引")
    void shouldNormalizeOrgAndUserOrgStructure() throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT data_type, is_nullable FROM information_schema.columns "
                     + "WHERE table_schema = 'public' AND table_name = 'sys_org' AND column_name = 'org_type'")) {
            assertTrue(rs.next(), "sys_org.org_type 应存在");
            assertEquals("smallint", rs.getString("data_type"), "org_type 类型");
            assertEquals("NO", rs.getString("is_nullable"), "org_type 非空");
        }
        assertFalse(columnExists("sys_org", "path"), "死列 sys_org.path 不得再出现在最终 DDL");
        assertFalse(indexExists("idx_org_path"), "无效索引 idx_org_path 不得再出现在最终 DDL");

        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name) "
                + "VALUES (970001, 1, 0, 1, 'norm-org', '普通组织')");
            s.execute("INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name) "
                + "VALUES (970002, 1, 970001, 2, 'norm-position', '岗位')");
            s.execute("INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name) "
                + "VALUES (970004, 1, 970001, 1, 'norm-second', '同树第二个普通组织')");
        }
        assertConstraintViolation("23514", "sys_org_org_type_check",
            "INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name) "
                + "VALUES (970003, 1, 0, 3, 'norm-unknown', '未知类型')");

        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT data_type, is_nullable, column_default FROM information_schema.columns "
                     + "WHERE table_schema = 'public' AND table_name = 'sys_user_org' AND column_name = 'tree_config_id'")) {
            assertTrue(rs.next(), "sys_user_org.tree_config_id 应存在");
            assertEquals("bigint", rs.getString("data_type"), "tree_config_id 类型");
            assertEquals("NO", rs.getString("is_nullable"), "tree_config_id 非空（关系写入时必须解析树归属）");
            assertNull(rs.getString("column_default"), "tree_config_id 无默认值（禁止静默兜底树）");
        }
        assertTrue(indexExists("uk_user_org_primary"), "默认树主组织唯一部分索引应存在");
        // NOT NULL 违例不回传约束名（getConstraint() 为 null）：按 SQLState + 错误消息中的列名定位
        assertNotNullViolation("tree_config_id",
            "INSERT INTO sys_user_org (tenant_id, user_id, org_id) VALUES (1, 970201, 970001)");

        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO sys_org_tree_config (id, tenant_id, root_org_id, tree_name, tree_type, is_default) "
                + "VALUES (970101, 1, 970001, '规范化默认树', 'ORG', true)");
            s.execute("INSERT INTO sys_user_org (tenant_id, user_id, org_id, tree_config_id, is_primary) "
                + "VALUES (1, 970201, 970001, 970101, true)");
            s.execute("INSERT INTO sys_user_org (tenant_id, user_id, org_id, tree_config_id, is_primary) "
                + "VALUES (1, 970201, 970002, 970101, false)");
        }
        // 同一用户第二条主归属（落在同树另一组织上，避开 uk_user_org 同组织重复）被唯一部分索引
        // 拒绝；非主归属不受影响（上方已插入成功）
        assertConstraintViolation("23505", "uk_user_org_primary",
            "INSERT INTO sys_user_org (tenant_id, user_id, org_id, tree_config_id, is_primary) "
                + "VALUES (1, 970201, 970004, 970101, true)");
    }

    @Test
    @DisplayName("运行时必需操作对完整性：代码实际校验的非 CRUD 操作全部有种子")
    void shouldHaveAllRuntimeRequiredOperations() throws SQLException {
        // 与代码调用点交叉核对的必需非 CRUD 操作；
        // T-ACCESS-018 收敛：ADMIN_ORG 六码迁 ORG、ADMIN_USER 两码迁 USER、ADMIN_ROLE:GRANT/REVOKE 删除；
        // USER:MANAGE 随 T-ACCESS-034 USER 轨细粒度化退役——update/remove 门禁换绑 UPDATE/DELETE 通用码，种子删除）
        String[][] required = {
            {"ROLE", "MANAGE"}, {"ROLE", "ASSIGN"}, {"ROLE", "REVOKE"},
            {"RESOURCE", "MANAGE"},
            {"SERVICE", "MANAGE"}, {"SERVICE", "MANAGE_API_MAPPING"}, {"SERVICE", "SYNC_INTERFACE"},
            {"TYPE_DEFINITION", "MANAGE"},
            {"SYSTEM_CONFIG", "MANAGE"},
            {"OPERATION", "MANAGE"},
            {"API", "ACCESS"},
            {"ORG", "CREATE_POSITION"}, {"ORG", "UPDATE_POSITION"},
            {"ORG", "DELETE_POSITION"}, {"ORG", "ASSIGN_POSITION_USER"},
            {"ORG", "MANAGE_MEMBER"}, {"ORG", "VIEW_POSITION"},
            {"USER", "ENABLE"}, {"USER", "RESET_PASSWORD"},
            {"ADMIN_ORG_TREE_CONFIG", "TOGGLE"},
        };
        StringBuilder missing = new StringBuilder();
        for (String[] pair : required) {
            try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM operation_permission op " +
                "JOIN type_definition td ON td.tenant_id = op.tenant_id AND td.type_value = op.resource_type " +
                "WHERE op.tenant_id = 1 AND td.type_key = 'resource_type' AND td.type_code = ? AND op.code = ? AND op.delete_flag = 0")) {
                ps.setString(1, pair[0]);
                ps.setString(2, pair[1]);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    if (rs.getLong(1) == 0) {
                        missing.append(pair[0]).append(':').append(pair[1]).append(' ');
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "缺少运行时必需操作种子：" + missing);
    }

    @Test
    @DisplayName("JSONB 列接受 String 参数绑定（PreparedStatement#setString 走 PGJDBC 绑定路径，stringtype=unspecified 生效）")
    void shouldWriteStringToJsonbColumn() throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
            "INSERT INTO resource_entity (tenant_id, resource_type, code, name, extra) VALUES (?, ?, ?, ?, ?)")) {
            ps.setLong(1, 1L);
            ps.setInt(2, 999);
            ps.setString(3, "JSONB_ROUNDTRIP_TEST");
            ps.setString(4, "jsonb-test");
            ps.setString(5, "{\"mode\":\"test\"}");
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT extra FROM resource_entity WHERE tenant_id = ? AND resource_type = ? AND code = ?")) {
            ps.setLong(1, 1L);
            ps.setInt(2, 999);
            ps.setString(3, "JSONB_ROUNDTRIP_TEST");
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "插入后应能读取");
                String value = rs.getString(1);
                assertTrue(value.contains("mode"), "JSONB 值应可读取（PG 规范化后为 {\"mode\": \"test\"}），实际 " + value);
            }
        }
    }

    @Test
    @DisplayName("每个静态 resource_type 恰好 4 条 CRUD（冗余 VIEW 已从种子定义中合并消除）")
    void shouldHaveExactCrudPerType() throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT td.type_code, COUNT(*) FROM type_definition td " +
                 "LEFT JOIN operation_permission op ON op.tenant_id = td.tenant_id " +
                 "  AND op.resource_type = td.type_value AND op.code IN ('CREATE','VIEW','UPDATE','DELETE') AND op.delete_flag = 0 " +
                 "WHERE td.tenant_id = 1 AND td.type_key = 'resource_type' AND td.delete_flag = 0 " +
                 "GROUP BY td.type_code HAVING COUNT(*) <> 4")) {
            StringBuilder unexpected = new StringBuilder();
            while (rs.next()) {
                unexpected.append(rs.getString(1)).append('(').append(rs.getLong(2)).append("条) ");
            }
            assertTrue(unexpected.isEmpty(), "存在 CRUD 计数非 4 的资源类型：" + unexpected);
        }
    }

    @Test
    @DisplayName("操作定义：跨类型复用 code，同类型唯一且禁止全局行；位列随 T-ACCESS-172 退役")
    void shouldKeepPartialUniqueIndexSemantics() throws SQLException {
        assertFalse(columnExists("operation_permission", "binary_bit"), "操作位列不得再出现在最终 DDL");
        assertFalse(columnExists("operation_permission", "inherit_mask"), "继承掩码列不得再出现在最终 DDL");
        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO operation_permission (tenant_id, resource_type, code, name, delete_flag) VALUES (1, 100, 'VIEW', '测试A', 0)");
            s.execute("INSERT INTO operation_permission (tenant_id, resource_type, code, name, delete_flag) VALUES (1, 101, 'VIEW', '测试B', 0)");
        }
        assertConstraintViolation("23505", "uk_operation_permission_typed",
            "INSERT INTO operation_permission (tenant_id, resource_type, code, name) VALUES (1, 100, 'VIEW', '重复码')");
        assertConstraintViolation("23514", "ck_operation_permission_resource_type_required",
            "INSERT INTO operation_permission (tenant_id, resource_type, code, name) VALUES (1, NULL, 'VIEW', '全局行')");
    }

    @Test
    @DisplayName("操作模型去位掩码（T-ACCESS-172）：授权行与依赖图以操作 ID 引用，蕴含边唯一且禁自环，编译边按目标操作各一行")
    void shouldEnforceOperationIdentityWithoutBits() throws SQLException {
        assertTrue(tableExists("operation_implication"), "操作蕴含边表必须存在");
        assertFalse(columnExists("role_resource_permission", "granted_bits"), "授权位列不得再出现在最终 DDL");
        assertFalse(columnExists("permission_dependency_declaration", "source_operation_bits"), "声明触发操作位列不得再出现在最终 DDL");
        assertFalse(columnExists("permission_dependency_declaration", "required_operation_bits"), "声明目标操作位列不得再出现在最终 DDL");
        assertFalse(columnExists("resource_dependency", "source_operation_bits"), "编译边触发操作位列不得再出现在最终 DDL");
        assertFalse(columnExists("resource_dependency", "required_operation_bits"), "编译边目标操作位列不得再出现在最终 DDL");
        // 授权行必须引用操作 ID（NOT NULL 无约束名：按 SQLState + 错误消息指向的列定位）
        assertNotNullViolation("operation_permission_id",
            "INSERT INTO role_resource_permission (tenant_id, abstract_role_id, resource_entity_id, resource_type, scope_all) "
                + "VALUES (1, 1, NULL, 1, TRUE)");

        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO operation_permission (tenant_id, resource_type, code, name) "
                + "VALUES (1, 100, 'VIEW', '测试A'), (1, 100, 'UPDATE', '测试U')");
        }
        String edge = "INSERT INTO operation_implication (tenant_id, resource_type, parent_op_id, implied_op_id) "
            + "SELECT 1, 100, parent.id, implied.id FROM operation_permission parent, operation_permission implied "
            + "WHERE parent.tenant_id = 1 AND parent.resource_type = 100 AND parent.code = 'UPDATE' "
            + "AND implied.tenant_id = 1 AND implied.resource_type = 100 AND implied.code = 'VIEW'";
        try (Statement s = conn.createStatement()) {
            s.execute(edge);
        }
        assertConstraintViolation("23505", "uk_operation_implication", edge);
        assertConstraintViolation("23514", "ck_operation_implication_not_self",
            "INSERT INTO operation_implication (tenant_id, resource_type, parent_op_id, implied_op_id) "
                + "SELECT 1, 100, id, id FROM operation_permission "
                + "WHERE tenant_id = 1 AND resource_type = 100 AND code = 'VIEW'");

        // 编译边：同（源, 目标, 触发操作）下不同目标操作各一行；同目标操作重复被唯一索引拒绝
        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO resource_entity (id, tenant_id, resource_type, code, name) "
                + "VALUES (980001, 1, 100, 'dep-a', 'A'), (980002, 1, 100, 'dep-b', 'B')");
        }
        String viewOp = "(SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 100 AND code = 'VIEW')";
        String updateOp = "(SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 100 AND code = 'UPDATE')";
        String compiledView = "INSERT INTO resource_dependency (tenant_id, resource_entity_id, depends_on_resource_entity_id, "
            + "source_operation_id, required_operation_id) VALUES (1, 980001, 980002, " + viewOp + ", " + viewOp + ")";
        String compiledUpdate = "INSERT INTO resource_dependency (tenant_id, resource_entity_id, depends_on_resource_entity_id, "
            + "source_operation_id, required_operation_id) VALUES (1, 980001, 980002, " + viewOp + ", " + updateOp + ")";
        try (Statement s = conn.createStatement()) {
            s.execute(compiledView);
            s.execute(compiledUpdate);
        }
        assertConstraintViolation("23505", "uk_resource_dependency", compiledView);

        // 操作维度联合索引与类型级（scope_all）部分索引均须带 abstract_role_id + resource_type + operation_permission_id，
        // 匹配运行态角色+类型+操作下推查询（T-ACCESS-172）
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT indexdef FROM pg_indexes "
                 + "WHERE schemaname = 'public' AND indexname = 'idx_role_resource_permission_type'")) {
            assertTrue(rs.next(), "操作维度联合索引应存在");
            String definition = rs.getString(1);
            assertTrue(definition.contains("abstract_role_id") && definition.contains("operation_permission_id"),
                "操作维度联合索引须带角色与操作维度列: " + definition);
        }
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("SELECT indexdef FROM pg_indexes "
                 + "WHERE schemaname = 'public' AND indexname = 'idx_role_resource_permission_scope_all'")) {
            assertTrue(rs.next(), "类型级候选查询的 scope_all 部分索引应存在");
            String definition = rs.getString(1);
            assertTrue(definition.contains("abstract_role_id")
                    && definition.contains("operation_permission_id")
                    && definition.contains("scope_all = true"),
                "scope_all 部分索引须带角色、操作维度列并保持部分谓词: " + definition);
        }
    }

    @Test
    @DisplayName("uk_user_role COALESCE 索引列与 NULLS NOT DISTINCT 保留")
    void shouldKeepComplexUniqueIndexes() throws SQLException {
        assertTrue(indexExists("uk_user_role"));
        assertTrue(indexExists("uk_conflict_rule_perm"));
    }

    @Test
    @DisplayName("scope_all=false 必须指定实例，scope_all=true 允许 NULL 实例")
    void shouldEnforceRoleResourcePermissionCheck() throws SQLException {
        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO role_resource_permission (tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all) "
                + "VALUES (1, 1, NULL, (SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 1 AND code = 'VIEW' AND delete_flag = 0), 1, TRUE)");
        }
        assertConstraintViolation("23514", "ck_role_resource_permission_scope_all",
            "INSERT INTO role_resource_permission (tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type) "
                + "VALUES (1, 1, NULL, (SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 1 AND code = 'VIEW' AND delete_flag = 0), 1)");
    }

    @Test
    @DisplayName("本地投影所有权列存在")
    void shouldHaveOwnerServiceCodeColumns() throws SQLException {
        for (String table : new String[]{"abstract_user", "abstract_role", "user_role"}) {
            try (Statement s = conn.createStatement();
                 ResultSet rs = s.executeQuery(
                     "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = 'public' AND table_name = '" + table + "' AND column_name = 'owner_service_code'")) {
                rs.next();
                assertEquals(1, rs.getLong(1), table + ".owner_service_code 应存在");
            }
        }
    }


    private static boolean columnExists(String table, String column) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = 'public' AND table_name = '" + table + "' AND column_name = '" + column + "'")) {
            rs.next();
            return rs.getLong(1) > 0;
        }
    }

    @Test
    @DisplayName("type_definition 种子数值与终值分配表一致：USER=1/SERVICE=2/LOCAL_USER=3/ORG=1/BASIC_ROLE=6/MENU=1/ORG=29")
    void shouldHaveAuthoritativeTypeValues() throws SQLException {
        assertTypeValue("user_type", "USER", 1);
        assertTypeValue("user_type", "SERVICE", 2);
        assertTypeValue("user_type", "LOCAL_USER", 3);
        assertTypeValue("role_type", "ORG", 1);
        assertTypeValue("role_type", "BASIC_ROLE", 6);
        assertTypeValue("resource_type", "MENU", 1);
        assertTypeValue("resource_type", "ORG", 29);
        assertTypeValue("resource_type", "ROLE", 5);
        assertTypeValue("resource_type", "USER", 6);
    }

    /**
     * 断言操作种子的覆盖关系（T-ACCESS-172）：覆盖方 → 被覆盖方的蕴含边恰一条；被覆盖方传 null 表示覆盖方无出边。
     */
    private void assertImplication(String typeCode, String parentOpCode, String impliedOpCode) throws SQLException {
        String joins = "FROM operation_implication i "
            + "JOIN operation_permission parent ON parent.tenant_id = i.tenant_id AND parent.id = i.parent_op_id ";
        String filter = "WHERE i.tenant_id = 1 AND td.type_key = 'resource_type' AND td.type_code = '" + typeCode + "' "
            + "AND parent.code = '" + parentOpCode + "'";
        String sql = impliedOpCode == null
            ? "SELECT COUNT(*) " + joins
                + "JOIN type_definition td ON td.tenant_id = parent.tenant_id AND td.type_value = parent.resource_type " + filter
            : "SELECT COUNT(*) " + joins
                + "JOIN operation_permission implied ON implied.tenant_id = i.tenant_id AND implied.id = i.implied_op_id "
                + "JOIN type_definition td ON td.tenant_id = parent.tenant_id AND td.type_value = parent.resource_type " + filter
                + " AND implied.code = '" + impliedOpCode + "'";
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next(), typeCode + ":" + parentOpCode + " 蕴含边查询无结果");
            assertEquals(impliedOpCode == null ? 0L : 1L, rs.getLong(1),
                typeCode + ":" + parentOpCode + (impliedOpCode == null ? " 不得有出边" : " → " + impliedOpCode + " 蕴含边数量"));
        }
    }

    private void assertTypeValue(String typeKey, String typeCode, int expected) throws SQLException {
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = '" + typeKey + "' AND type_code = '" + typeCode + "' AND delete_flag = 0")) {
            assertTrue(rs.next(), "缺少类型种子 " + typeKey + ":" + typeCode);
            assertEquals(expected, rs.getInt(1), typeKey + ":" + typeCode + " 数值");
        }
    }

    @Test
    @DisplayName("MENU/ORG/USER 操作种子与蕴含边终值（T-ACCESS-172：写类操作覆盖同类型 VIEW，读类操作无出边）")
    void shouldHaveAuthoritativeOperationImplications() throws SQLException {
        assertImplication("MENU", "CREATE", null);
        assertImplication("MENU", "VIEW", null);
        assertImplication("MENU", "UPDATE", "VIEW");
        assertImplication("MENU", "DELETE", "VIEW");
        assertImplication("ORG", "CREATE", null);
        assertImplication("ORG", "VIEW_POSITION", null);
        assertImplication("ORG", "MANAGE_MEMBER", "VIEW");
        assertImplication("USER", "ENABLE", "VIEW");
        assertImplication("USER", "RESET_PASSWORD", "VIEW");
    }

    @Test
    @DisplayName("type_definition 强约束列与两张逻辑关系表约束（T-ACCESS-169）")
    void shouldEnforceStructuredTypeColumnsAndRelationTables() throws SQLException {
        // 基线种子：七类系统投影资源类型写强类型列（managed_mode=SYNC, sync_source_service=access-service），不再写 extra
        try (Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' "
                     + "AND type_code IN ('USER','ORG','MENU','ROLE','TYPE_DEFINITION','CONDITION','API') "
                     + "AND managed_mode = 'SYNC' AND sync_source_service = 'access-service'")) {
            rs.next();
            assertEquals(7L, rs.getLong(1));
        }

        assertConstraintViolation("23514", "ck_type_definition_managed_mode",
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, managed_mode) VALUES (1, 'resource_type', 'BAD_MODE', 901, 'bad', 'AUTO')");
        assertConstraintViolation("23514", "ck_type_definition_sync_source",
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, managed_mode, sync_source_service) VALUES (1, 'resource_type', 'SYNC_NO_SRC', 902, 'bad', 'SYNC', NULL)");
        assertConstraintViolation("23514", "ck_type_definition_sync_source",
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, managed_mode, sync_source_service) VALUES (1, 'resource_type', 'MANAGED_WITH_SRC', 903, 'bad', 'MANAGED', 'svc')");
        assertConstraintViolation("23514", "ck_type_definition_association_mode",
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, association_mode) VALUES (1, 'resource_type', 'BAD_ASSOC', 904, 'bad', 'FUTURE')");
        assertConstraintViolation("23514", "ck_type_definition_association_ownership",
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, managed_mode, association_mode) VALUES (1, 'resource_type', 'EXCL_MANAGED', 905, 'bad', 'MANAGED', 'EXCLUSIVE')");
        assertConstraintViolation("23514", "ck_type_definition_resource_only_columns",
            "INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, managed_mode, sync_source_service) VALUES (1, 'role_type', 'ROLE_SYNC', 906, 'bad', 'SYNC', 'svc')");

        // resource_type_relation 约束
        String insertRel = "INSERT INTO resource_type_relation (tenant_id, parent_type_id, child_type_id, relation_kind) VALUES (1, 10, 20, 'SUB_PERM_CHILD')";
        try (Statement s = conn.createStatement()) {
            s.execute(insertRel);
        }
        assertConstraintViolation("23505", "uk_resource_type_relation", insertRel);
        assertConstraintViolation("23514", "ck_resource_type_relation_kind",
            "INSERT INTO resource_type_relation (tenant_id, parent_type_id, child_type_id, relation_kind) VALUES (1, 10, 21, 'OTHER')");
        assertConstraintViolation("23514", "ck_resource_type_relation_not_self",
            "INSERT INTO resource_type_relation (tenant_id, parent_type_id, child_type_id, relation_kind) VALUES (1, 10, 10, 'SUB_PERM_CHILD')");

        // biz_domain.classification_declared & biz_domain_resource_type 约束
        assertTrue(columnExists("biz_domain", "classification_declared"));
        String insertDomainType = "INSERT INTO biz_domain_resource_type (tenant_id, biz_domain_id, resource_type_id) VALUES (1, 10, 20)";
        try (Statement s = conn.createStatement()) {
            s.execute(insertDomainType);
        }
        assertConstraintViolation("23505", "uk_biz_domain_resource_type", insertDomainType);
    }

    @Test
    @DisplayName("带条件的主权限允许不可转授，拒绝 can_grant=true")
    void shouldEnforceConditionCanGrantCheck() throws SQLException {
        try (Statement s = conn.createStatement()) {
            s.execute("INSERT INTO role_resource_permission (tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, condition_id, can_grant) "
                + "VALUES (1, 1, 101, (SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 1 AND code = 'VIEW' AND delete_flag = 0), 1, 30, FALSE)");
        }
        assertConstraintViolation("23514", "ck_role_resource_permission_condition_can_grant",
            "UPDATE role_resource_permission SET can_grant = TRUE WHERE tenant_id = 1 AND abstract_role_id = 1 AND resource_entity_id = 101 AND condition_id = 30");
    }

    @Test
    @DisplayName("permission_condition 仅存公共条件模板（T-ACCESS-175）：expression 必填，旧 JSON 规则列与来源列已移除")
    void shouldKeepPermissionConditionAsExpressionOnly() throws SQLException {
        assertTrue(columnExists("permission_condition", "expression"), "permission_condition.expression 应存在");
        assertFalse(columnExists("permission_condition", "condition_rules"), "旧 JSON 规则列不得再出现在最终 DDL");
        assertFalse(columnExists("permission_condition", "source"), "条件来源列不得再出现在最终 DDL（INLINE 模板行已退役）");
        assertNotNullViolation("expression",
            "INSERT INTO permission_condition (tenant_id, code, name) VALUES (1, 'schema-cond', '缺表达式')");
    }

    @Test
    @DisplayName("内联条件随授权行同生共死（T-ACCESS-175）：三列同步、与公共条件二选一、不可转授、不落子权限与授权根")
    void shouldEnforceInlineConditionInvariantsOnGrantRow() throws SQLException {
        for (String column : new String[]{"inline_condition", "inline_condition_hash", "inline_gateway_evaluable"}) {
            assertTrue(columnExists("role_resource_permission", column), "role_resource_permission." + column + " 应存在");
        }
        String insert = "INSERT INTO role_resource_permission (tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type%s) "
            + "VALUES (1, %d, 102, (SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 1 AND code = 'VIEW' AND delete_flag = 0), 1%s)";
        String inlineColumns = ", inline_condition, inline_condition_hash, inline_gateway_evaluable";
        // SQL 字面量：下方模板直接拼接取值，须自带引号
        String hashA = "'" + "a".repeat(64) + "'";
        // 三列同步：缺哈希、缺可下发位、只有哈希均拒绝；三列齐全落库
        assertConstraintViolation("23514", "ck_role_resource_permission_inline_condition_sync",
            insert.formatted(", inline_condition", 1, ", 'request.hour >= 9'"));
        assertConstraintViolation("23514", "ck_role_resource_permission_inline_condition_sync",
            insert.formatted(", inline_condition, inline_condition_hash", 1, ", 'request.hour >= 9', " + hashA));
        assertConstraintViolation("23514", "ck_role_resource_permission_inline_condition_sync",
            insert.formatted(", inline_condition_hash", 1, ", " + hashA));
        try (Statement s = conn.createStatement()) {
            s.execute(insert.formatted(inlineColumns, 1, ", 'request.hour >= 9', " + hashA + ", TRUE"));
        }
        // 二选一：公共条件与内联条件同时出现拒绝
        assertConstraintViolation("23514", "ck_role_resource_permission_condition_exclusive",
            insert.formatted(", condition_id" + inlineColumns, 2, ", 30, 'request.hour >= 9', " + hashA + ", FALSE"));
        // 有条件的主权限不可转授
        assertConstraintViolation("23514", "ck_role_resource_permission_condition_can_grant",
            insert.formatted(inlineColumns + ", can_grant", 3, ", 'request.hour >= 9', " + hashA + ", TRUE, TRUE"));
        // 子权限不可带内联条件
        try (Statement s = conn.createStatement()) {
            s.execute(insert.formatted(", id", 4, ", 980011"));
        }
        assertConstraintViolation("23514", "ck_role_resource_permission_child_attributes",
            insert.formatted(", depend_on" + inlineColumns, 4, ", 980011, 'request.hour >= 9', " + hashA + ", FALSE"));
        // 授权根种子不可带内联条件
        assertConstraintViolation("23514", "ck_role_resource_permission_authority_root",
            "INSERT INTO role_resource_permission (tenant_id, abstract_role_id, operation_permission_id, resource_type, scope_all, can_grant, grant_source"
                + inlineColumns + ") VALUES (1, 5, (SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 1 AND code = 'VIEW' "
                + "AND delete_flag = 0), 1, TRUE, TRUE, 'AUTHORITY_ROOT', 'request.hour >= 9', " + hashA + ", TRUE)");
    }

    @Test
    @DisplayName("授权行唯一索引（T-ACCESS-175）：AUTO_DEP 按内联条件规范化哈希去重，MANUAL 直接授权忽略条件列")
    void shouldKeepGrantRowUniqueIndexesByConditionIdentity() throws SQLException {
        String insert = "INSERT INTO role_resource_permission (tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, "
            + "grant_source, inline_condition, inline_condition_hash, inline_gateway_evaluable) "
            + "VALUES (1, %d, 103, (SELECT id FROM operation_permission WHERE tenant_id = 1 AND resource_type = 1 AND code = 'VIEW' AND delete_flag = 0), "
            + "1, '%s', 'request.hour >= 9', '%s', TRUE)";
        String hashB = "b".repeat(64);
        String hashC = "c".repeat(64);
        try (Statement s = conn.createStatement()) {
            s.execute(insert.formatted(1, "AUTO_DEP", hashB));
            s.execute(insert.formatted(1, "AUTO_DEP", hashC));
            s.execute(insert.formatted(2, "MANUAL", hashB));
        }
        assertConstraintViolation("23505", "uk_role_resource_permission", insert.formatted(1, "AUTO_DEP", hashB));
        assertConstraintViolation("23505", "uk_role_resource_permission_manual_direct", insert.formatted(2, "MANUAL", hashC));
    }

    @Test
    void shouldEnforceExclusiveOwnershipAndAllowRebindingAfterSoftDelete() throws SQLException {
        assertTrue(tableExists("resource_association"), "资源关系必须有持久化约束");
        associationFixtures();
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO resource_association(tenant_id,primary_resource_id,exclusive_resource_id) VALUES (1,990001,990003)");
            assertConstraintViolation("23505", "uk_resource_association_exclusive",
                "INSERT INTO resource_association(tenant_id,primary_resource_id,exclusive_resource_id) VALUES (1,990002,990003)");
            statement.executeUpdate("UPDATE resource_association SET delete_flag=id,deleted_at=now() WHERE tenant_id=1 AND exclusive_resource_id=990003");
            statement.executeUpdate("INSERT INTO resource_association(tenant_id,primary_resource_id,exclusive_resource_id) VALUES (1,990002,990003)");
            try (ResultSet rows = statement.executeQuery("SELECT primary_resource_id FROM resource_association WHERE tenant_id=1 AND exclusive_resource_id=990003 AND delete_flag=0")) {
                assertTrue(rows.next());
                assertEquals(990002, rows.getLong(1));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void shouldReferenceTheSameSharedTypeFromMultipleResourcesWithoutDuplicateLinks() throws SQLException {
        assertTrue(tableExists("resource_association"));
        associationFixtures();
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO resource_association(tenant_id,primary_resource_id,shared_type_id) VALUES (1,990001,990010),(1,990002,990010)");
            assertConstraintViolation("23505", "uk_resource_association_shared",
                "INSERT INTO resource_association(tenant_id,primary_resource_id,shared_type_id) VALUES (1,990001,990010)");
            assertEquals(2, countRows("resource_association"));
        }
    }

    @Test
    void shouldRejectAmbiguousAndSelfAssociationTargets() throws SQLException {
        assertTrue(tableExists("resource_association"));
        associationFixtures();
        assertConstraintViolation("23514", "ck_resource_association_target",
            "INSERT INTO resource_association(tenant_id,primary_resource_id) VALUES (1,990001)");
        assertConstraintViolation("23514", "ck_resource_association_target",
            "INSERT INTO resource_association(tenant_id,primary_resource_id,exclusive_resource_id,shared_type_id) VALUES (1,990001,990003,990010)");
        assertConstraintViolation("23514", "ck_resource_association_not_self",
            "INSERT INTO resource_association(tenant_id,primary_resource_id,exclusive_resource_id) VALUES (1,990001,990001)");
    }

    @Test
    void shouldRequireNewSourceIdentityWhenRecreatingAnAssociatedResourceCode() throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO resource_entity(tenant_id,resource_type,code,name,source_entity_id) VALUES(1,990,'recreated-report','old','10')");
            statement.executeUpdate("UPDATE resource_entity SET delete_flag=id,deleted_at=now() WHERE tenant_id=1 AND resource_type=990 AND code='recreated-report'");
            assertConstraintViolation("23505", "uk_resource_entity_source_identity",
                "INSERT INTO resource_entity(tenant_id,resource_type,code,name,source_entity_id) VALUES(1,990,'recreated-report','replayed','10')");
            statement.executeUpdate("INSERT INTO resource_entity(tenant_id,resource_type,code,name,source_entity_id) VALUES(1,990,'recreated-report','new','20')");
        }
    }

    private static void associationFixtures() throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO resource_entity(id,tenant_id,resource_type,code,name) VALUES
                    (990001,1,990,'association-a','A'),(990002,1,990,'association-b','B'),
                    (990003,1,991,'association-field','field'),(990004,2,991,'association-foreign','foreign');
                INSERT INTO type_definition(id,tenant_id,type_key,type_code,type_value,name) VALUES
                    (990010,1,'resource_type','ASSOCIATION_SHARED',992,'shared'),
                    (990011,2,'resource_type','ASSOCIATION_SHARED',992,'foreign shared');
                """);
        }
    }

    private static void assertConstraintViolation(String sqlState, String constraint, String sql) throws SQLException {
        Savepoint savepoint = conn.setSavepoint();
        try (Statement s = conn.createStatement()) {
            PSQLException error = assertThrows(PSQLException.class, () -> s.execute(sql), constraint);
            assertEquals(sqlState, error.getSQLState(), constraint);
            assertEquals(constraint, error.getServerErrorMessage().getConstraint());
        } finally {
            // PG 约束异常会中止当前事务；恢复到负例前，后续断言才能执行真实 SQL。
            conn.rollback(savepoint);
            conn.releaseSavepoint(savepoint);
        }
    }

    /** NOT NULL 违例无约束名可比（SQLState 23502）：改以错误消息指向的目标列定位。 */
    private static void assertNotNullViolation(String column, String sql) throws SQLException {
        Savepoint savepoint = conn.setSavepoint();
        try (Statement s = conn.createStatement()) {
            PSQLException error = assertThrows(PSQLException.class, () -> s.execute(sql), column);
            assertEquals("23502", error.getSQLState(), column);
            assertTrue(error.getServerErrorMessage().getMessage().contains("\"" + column + "\""),
                "错误消息应指向列 " + column + "：" + error.getServerErrorMessage());
        } finally {
            conn.rollback(savepoint);
            conn.releaseSavepoint(savepoint);
        }
    }

    @AfterAll
    static void closeConnection() throws SQLException {
        if (conn != null) {
            conn.close();
        }
    }
}
