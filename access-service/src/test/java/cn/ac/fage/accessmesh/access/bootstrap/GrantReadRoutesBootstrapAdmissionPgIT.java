package cn.ac.fage.accessmesh.access.bootstrap;

import cn.ac.fage.accessmesh.access.engine.service.PermissionAdmissionAppService;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.it.TenantTestSupport;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T-ACCESS-174 角色授权只读/分档端点网关准入验收（真实 PG + Redis + bootstrap 固定图）。
 * <p>
 * 锁定 {@link BootstrapGraphDefinition} 中 {@code list}、{@code sub-perm-allowed-types}、
 * {@code preview-grant-plan} 绑定 {@code ROLE:VIEW} 后的双侧准入行为：
 * ① 仅持 {@code ROLE:VIEW} 的用户通过角色授权读/分档端点准入（旧映射为 MANAGE 时必红），但仍被
 * {@code apply-grant-plan} 拒绝；
 * ② 首管理员仅持 {@code ROLE:MANAGE}（无直接 VIEW 授权行），经 {@code operation_implication}
 * （MANAGE → VIEW）通过全部读/分档端点与 {@code apply-grant-plan}；
 * ③ 无角色权限用户对以上端点均拒绝。
 * </p>
 */
class GrantReadRoutesBootstrapAdmissionPgIT extends SharedPgItBase {

    private static final Long TENANT = 1L;
    private static final String BOOTSTRAP_PASSWORD = "GrantRead-IT-2026!";
    private static final String SERVICE_CODE = BootstrapGraphDefinition.API_SERVICE_CODE;
    private static final List<String> READ_PATHS = List.of(
        "/api/access/role-resource-permission/list",
        "/api/access/role-resource-permission/sub-perm-allowed-types",
        "/api/access/role-resource-permission/preview-grant-plan"
    );
    private static final String APPLY_PATH = "/api/access/role-resource-permission/apply-grant-plan";
    /** 外部人员主体类型码（预置 user_type 种子 USER）：本类直插的只读用户与无权限用户夹具 */
    private static final String SUBJECT_TYPE_USER = "USER";
    /** 本地登录主体类型码（预置 user_type 种子 LOCAL_USER）：首管理员经本地投影落 abstract_user */
    private static final String SUBJECT_TYPE_LOCAL_USER = "LOCAL_USER";

    @Autowired
    private AccessBootstrapInitializer initializer;
    @Autowired
    private PermissionAdmissionAppService admission;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void enableTenant() {
        TenantTestSupport.enableFixture(jdbc, redis, TENANT);
    }

    @Test
    @DisplayName("bootstrap 固定图下 ROLE:VIEW 用户通过角色授权读/分档端点准入且拒写；ROLE:MANAGE 管理员经蕴含覆盖全部放行；无权限用户全拒")
    void roleViewUserAndManageAdminAdmissionOnGrantRoutes() {
        initializer.initialize(TENANT, BOOTSTRAP_PASSWORD);

        Long adminUserId = jdbc.queryForObject(
            "SELECT id FROM sys_user WHERE tenant_id = ? AND username = ? AND delete_flag = 0",
            Long.class, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);
        assertThat(adminUserId).isNotNull();

        Integer userSubjectType = typeValue("user_type", "USER");
        Integer basicRoleType = typeValue("role_type", "BASIC_ROLE");
        Integer roleResourceType = typeValue("resource_type", "ROLE");
        Long roleViewOpId = OperationFixtures.operationId(jdbc, TENANT, roleResourceType, "VIEW");

        // 构造仅持 ROLE:VIEW 的只读用户（不持 ROLE:MANAGE）
        Long viewerUserId = 980101L;
        Long viewerRoleId = 980201L;
        jdbc.update(
            "INSERT INTO abstract_user (id, tenant_id, user_type, external_id, name, enabled) "
                + "VALUES (?, ?, ?, ?, '只读角色查看员', true)",
            viewerUserId, TENANT, userSubjectType, String.valueOf(viewerUserId));
        jdbc.update(
            "INSERT INTO abstract_role (id, tenant_id, role_type, external_id, name, status, sort_order, delete_flag) "
                + "VALUES (?, ?, ?, 'role-viewer-only', '角色只读', 1, 0, 0)",
            viewerRoleId, TENANT, basicRoleType);
        jdbc.update(
            "INSERT INTO user_role (id, tenant_id, abstract_user_id, target_type, target_id, delete_flag) "
                + "VALUES (980301, ?, ?, 'ROLE', ?, 0)",
            TENANT, viewerUserId, viewerRoleId);
        jdbc.update(
            "INSERT INTO role_resource_permission "
                + "(id, tenant_id, abstract_role_id, resource_type, resource_entity_id, scope_all, "
                + "operation_permission_id, can_grant, grant_source, delete_flag) "
                + "VALUES (980401, ?, ?, ?, NULL, true, ?, false, 'MANUAL', 0)",
            TENANT, viewerRoleId, roleResourceType, roleViewOpId);

        // 构造无任何角色的普通用户（负向锁）
        Long plainUserId = 980102L;
        jdbc.update(
            "INSERT INTO abstract_user (id, tenant_id, user_type, external_id, name, enabled) "
                + "VALUES (?, ?, ?, ?, '无权限用户', true)",
            plainUserId, TENANT, userSubjectType, String.valueOf(plainUserId));

        // 1. 仅持 ROLE:VIEW 用户：在线准入读/分档端点放行，写入口拒绝
        for (String path : READ_PATHS) {
            InterfaceAdmissionResp resp = checkAdmission(SUBJECT_TYPE_USER, viewerUserId, path);
            assertThat(resp.decision())
                .as("仅持 ROLE:VIEW 的用户应通过网关准入: %s（reason=%s）", path, resp.reason())
                .isEqualTo("MAY_ENTER");
        }
        InterfaceAdmissionResp viewerApply = checkAdmission(SUBJECT_TYPE_USER, viewerUserId, APPLY_PATH);
        assertThat(viewerApply.decision())
            .as("仅持 ROLE:VIEW 的用户不得通过 apply-grant-plan 准入")
            .isEqualTo("DENY");
        assertThat(viewerApply.reason()).isEqualTo("NO_CANDIDATE");

        // 1b. 快照侧校验：读/分档路由要求 ROLE:VIEW，写入口要求 ROLE:MANAGE；只读用户仅具 ROLE:VIEW 候选
        //（路由表构建成功同时说明 bootstrap 固定图的路由模式都是网关可编译的形态）
        InterfaceAdmissionRoutesResp viewerRoutes = routes();
        for (String path : READ_PATHS) {
            assertThat(viewerRoutes.routes())
                .anySatisfy(r -> {
                    assertThat(r.httpMethod()).isEqualTo("POST");
                    assertThat(r.pathPattern()).isEqualTo(path);
                    assertThat(r.requiredPermission().resourceTypeCode()).isEqualTo("ROLE");
                    assertThat(r.requiredPermission().operationCode()).isEqualTo("VIEW");
                });
        }
        assertThat(viewerRoutes.routes())
            .anySatisfy(r -> {
                assertThat(r.httpMethod()).isEqualTo("POST");
                assertThat(r.pathPattern()).isEqualTo(APPLY_PATH);
                assertThat(r.requiredPermission().resourceTypeCode()).isEqualTo("ROLE");
                assertThat(r.requiredPermission().operationCode()).isEqualTo("MANAGE");
            });
        assertThat(candidates(SUBJECT_TYPE_USER, viewerUserId).operationCandidates())
            .anyMatch(c -> "ROLE".equals(c.resourceTypeCode()) && "VIEW".equals(c.operationCode()))
            .noneMatch(c -> "ROLE".equals(c.resourceTypeCode()) && "MANAGE".equals(c.operationCode()));

        // 2. 首管理员（仅持 ROLE:MANAGE，无直接 ROLE:VIEW 行）：经 MANAGE -> VIEW 覆盖关系全部放行
        for (String path : READ_PATHS) {
            InterfaceAdmissionResp resp = checkAdmission(SUBJECT_TYPE_LOCAL_USER, adminUserId, path);
            assertThat(resp.decision())
                .as("首管理员持 ROLE:MANAGE 应经蕴含边覆盖通过读/分档端点准入: %s（reason=%s）", path, resp.reason())
                .isEqualTo("MAY_ENTER");
        }
        assertThat(checkAdmission(SUBJECT_TYPE_LOCAL_USER, adminUserId, APPLY_PATH).decision()).isEqualTo("MAY_ENTER");

        assertThat(candidates(SUBJECT_TYPE_LOCAL_USER, adminUserId).operationCandidates())
            .anyMatch(c -> "ROLE".equals(c.resourceTypeCode()) && "VIEW".equals(c.operationCode()))
            .anyMatch(c -> "ROLE".equals(c.resourceTypeCode()) && "MANAGE".equals(c.operationCode()));

        // 3. 无权限用户：以上端点全部拒绝
        for (String path : READ_PATHS) {
            assertThat(checkAdmission(SUBJECT_TYPE_USER, plainUserId, path).decision()).isEqualTo("DENY");
        }
        assertThat(checkAdmission(SUBJECT_TYPE_USER, plainUserId, APPLY_PATH).decision()).isEqualTo("DENY");
    }

    private InterfaceAdmissionResp checkAdmission(String subjectTypeCode, Long userId, String path) {
        return admission.interfaceAdmission(TENANT,
            new InterfaceAdmissionReq(subjectTypeCode, String.valueOf(userId), SERVICE_CODE, "POST", path, Map.of()));
    }

    private InterfaceAdmissionCandidatesResp candidates(String subjectTypeCode, Long userId) {
        return admission.interfaceAdmissionCandidates(TENANT,
            new InterfaceAdmissionCandidatesReq(subjectTypeCode, String.valueOf(userId), SERVICE_CODE));
    }

    private InterfaceAdmissionRoutesResp routes() {
        return admission.interfaceAdmissionRoutes(TENANT, new InterfaceAdmissionRoutesReq(SERVICE_CODE));
    }

    private Integer typeValue(String typeKey, String typeCode) {
        return jdbc.queryForObject(
            "SELECT type_value FROM type_definition WHERE tenant_id = ? AND type_key = ? AND type_code = ? AND delete_flag = 0",
            Integer.class, TENANT, typeKey, typeCode);
    }
}
