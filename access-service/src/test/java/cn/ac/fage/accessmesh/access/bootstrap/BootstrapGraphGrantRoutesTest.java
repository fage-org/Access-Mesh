package cn.ac.fage.accessmesh.access.bootstrap;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T-ACCESS-174 bootstrap 固定图角色授权端点准入绑定锁定。
 */
class BootstrapGraphGrantRoutesTest {

    @Test
    @DisplayName("角色授权读/分档端点绑定 ROLE:VIEW，apply-grant-plan 维持 ROLE:MANAGE")
    void grantReadAndTieredRoutesMustBindRoleViewWhileApplyBindsRoleManage() {
        Map<String, BootstrapGraphDefinition.ApiRoute> byPath = BootstrapGraphDefinition.apiRoutes().stream()
            .collect(Collectors.toMap(BootstrapGraphDefinition.ApiRoute::path, Function.identity()));

        for (String readPath : new String[] {
            "/api/access/role-resource-permission/list",
            "/api/access/role-resource-permission/sub-perm-allowed-types",
            "/api/access/role-resource-permission/preview-grant-plan"
        }) {
            BootstrapGraphDefinition.ApiRoute route = byPath.get(readPath);
            assertThat(route).as("路由应存在: %s", readPath).isNotNull();
            assertThat(route.withMapping()).isTrue();
            assertThat(route.requiredTypeCode()).isEqualTo(ResourceTypeCode.ROLE);
            assertThat(route.requiredOperationCode()).isEqualTo(OperationCode.VIEW);
        }

        BootstrapGraphDefinition.ApiRoute applyRoute = byPath.get("/api/access/role-resource-permission/apply-grant-plan");
        assertThat(applyRoute).isNotNull();
        assertThat(applyRoute.withMapping()).isTrue();
        assertThat(applyRoute.requiredTypeCode()).isEqualTo(ResourceTypeCode.ROLE);
        assertThat(applyRoute.requiredOperationCode()).isEqualTo(OperationCode.MANAGE);

        // T-ACCESS-175：表达式实时校验已迁至 Gateway authenticated-only-paths，不绑 CONDITION:VIEW
        assertThat(byPath).doesNotContainKey("/api/access/permission-condition/check-expression");
    }
}
