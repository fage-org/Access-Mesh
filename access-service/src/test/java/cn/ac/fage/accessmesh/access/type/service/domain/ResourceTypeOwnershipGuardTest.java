package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ServiceConfigDomainService;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ResourceTypeOwnershipGuard} 单元测试（T-ACCESS-169：全面切换至结构化列与关系表，
 * 拒绝旧安全键写入 {@code extra}，取消子权限白名单通配 {@code *}）。
 */
@ExtendWith(MockitoExtension.class)
class ResourceTypeOwnershipGuardTest {

    private static final Long TENANT = 1L;

    @Mock private TypeDefinitionMapper typeDefinitionMapper;
    @Mock private ServiceConfigDomainService serviceConfigDomainService;
    @Mock private ResourceEntityDomainService resourceEntityDomainService;

    private ResourceTypeOwnershipGuard guard;

    @BeforeEach
    void setUp() {
        guard = new ResourceTypeOwnershipGuard(
            typeDefinitionMapper,
            serviceConfigDomainService,
            resourceEntityDomainService,
            JsonMapper.builder().configureForJackson2().build()
        );
    }

    private static TypeDefinition resourceType(Long id, String code, Integer value,
                                               String managedMode, String syncSourceService, String associationMode) {
        TypeDefinition td = new TypeDefinition();
        td.setId(id);
        td.setTenantId(TENANT);
        td.setTypeKey("resource_type");
        td.setTypeCode(code);
        td.setTypeValue(value);
        td.setManagedMode(managedMode);
        td.setSyncSourceService(syncSourceService);
        td.setAssociationMode(associationMode);
        return td;
    }

    private static ServiceConfig serviceConfig(String code, Integer status) {
        ServiceConfig cfg = new ServiceConfig();
        cfg.setTenantId(TENANT);
        cfg.setServiceCode(code);
        cfg.setStatus(status);
        cfg.setDeleteFlag(0L);
        return cfg;
    }

    // ---- ownershipOf ----

    @Test
    @DisplayName("ownershipOf：从结构化列读取有效所有权，缺省 MANAGED")
    void ownershipOf_shouldReadStructuredColumns() {
        assertThat(guard.ownershipOf(null)).isEqualTo(ResourceTypeOwnershipGuard.Ownership.MANAGED);
        assertThat(guard.ownershipOf(resourceType(1L, "MENU", 1, null, null, "NONE")))
            .isEqualTo(ResourceTypeOwnershipGuard.Ownership.MANAGED);
        assertThat(guard.ownershipOf(resourceType(2L, "HR_ORG", 5, "MANAGED", null, "NONE")))
            .isEqualTo(ResourceTypeOwnershipGuard.Ownership.MANAGED);

        ResourceTypeOwnershipGuard.Ownership sync = guard.ownershipOf(
            resourceType(3L, "HR_ORG", 5, "SYNC", "hr-service", "NONE"));
        assertThat(sync.managedMode()).isEqualTo(ResourceTypeOwnershipGuard.MODE_SYNC);
        assertThat(sync.syncOwnedBy("hr-service")).isTrue();
        assertThat(sync.syncOwnedBy("other-service")).isFalse();
    }

    // ---- rejectLegacySecurityKeysInExtra ----

    @Test
    @DisplayName("rejectLegacySecurityKeysInExtra：拒绝 5 个旧安全键及非法 JSON，允许纯展示键")
    void rejectLegacySecurityKeysInExtra_shouldRejectForbiddenKeys() {
        assertThatCode(() -> guard.rejectLegacySecurityKeysInExtra(null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.rejectLegacySecurityKeysInExtra("  ")).doesNotThrowAnyException();
        assertThatCode(() -> guard.rejectLegacySecurityKeysInExtra("{\"displayColor\":\"#fff\"}")).doesNotThrowAnyException();

        for (String bad : List.of(
            "{\"managedMode\":\"SYNC\"}",
            "{\"syncSourceService\":\"hr-service\"}",
            "{\"associationMode\":\"EXCLUSIVE\"}",
            "{\"associationParentTypeCodes\":[\"REPORT\"]}",
            "{\"grantOriginRole\":{\"roleTypeCode\":\"BASIC_ROLE\",\"roleExternalId\":\"a\"}}",
            "not-json"
        )) {
            assertThatThrownBy(() -> guard.rejectLegacySecurityKeysInExtra(bad))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ---- validateAndResolveDeclaration ----

    @Test
    @DisplayName("强类型声明校验：合法 MANAGED/SYNC/EXCLUSIVE/SHARED 均通过并解析父类型")
    void validateAndResolveDeclaration_shouldAcceptValidDeclarations() {
        when(serviceConfigDomainService.selectByTenantAndServiceCode(TENANT, "hr-service"))
            .thenReturn(serviceConfig("hr-service", 1));
        TypeDefinition report = resourceType(10L, "REPORT", 10, "SYNC", "hr-service", "NONE");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(TENANT, "resource_type", Set.of("REPORT")))
            .thenReturn(List.of(report));

        var managed = guard.validateAndResolveDeclaration(TENANT, "resource_type", "MENU", false,
            "MANAGED", null, "NONE", null);
        assertThat(managed.ownership()).isEqualTo(ResourceTypeOwnershipGuard.Ownership.MANAGED);
        assertThat(managed.associationMode()).isEqualTo(Mode.NONE);

        var exclusive = guard.validateAndResolveDeclaration(TENANT, "resource_type", "FIELD", false,
            "SYNC", "hr-service", "EXCLUSIVE", List.of("report"));
        assertThat(exclusive.ownership().syncOwnedBy("hr-service")).isTrue();
        assertThat(exclusive.associationMode()).isEqualTo(Mode.EXCLUSIVE);
        assertThat(exclusive.associationParents()).containsExactly(report);

        var shared = guard.validateAndResolveDeclaration(TENANT, "resource_type", "SCOPE", false,
            "MANAGED", null, "SHARED", List.of("REPORT"));
        assertThat(shared.associationMode()).isEqualTo(Mode.SHARED);
        assertThat(shared.associationParents()).containsExactly(report);
    }

    @Test
    @DisplayName("强类型声明校验：拒绝非法模式/来源/非 resource_type/归属所有权矛盾/自引用")
    void validateAndResolveDeclaration_shouldRejectInvalidCombinations() {
        when(serviceConfigDomainService.selectByTenantAndServiceCode(TENANT, "hr-service"))
            .thenReturn(serviceConfig("hr-service", 0));

        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "role_type", "CUSTOM", false,
            "SYNC", "hr-service", "NONE", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "role_type", "CUSTOM", false,
            "MANAGED", null, "SHARED", List.of("REPORT"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "AUTO", null, "NONE", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", null, "NONE", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "MANAGED", "hr-service", "NONE", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", " hr-service ", "NONE", null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("首尾空白");
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", "hr-service", "NONE", null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("未注册或未启用");
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", "access-service", "NONE", null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("仅系统预置类型");
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "API", true,
            "SYNC", "hr-service", "NONE", null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("API 类型");
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "FIELD", false,
            "MANAGED", null, "EXCLUSIVE", List.of("REPORT"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "FIELD", false,
            "MANAGED", null, "NONE", List.of("REPORT"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "SCOPE", false,
            "MANAGED", null, "SHARED", List.of("SCOPE"))).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("自身");
        assertThatCode(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "API", true,
            "SYNC", "access-service", "NONE", null)).doesNotThrowAnyException();
    }

    // ---- validateAndResolveSubPermChildren ----

    @Test
    @DisplayName("子权限白名单校验：拒绝通配 *、自身引用、未知类型，接受显式白名单并转大写")
    void validateAndResolveSubPermChildren_shouldEnforceNoWildcardAndNoSelf() {
        TypeDefinition button = resourceType(20L, "BUTTON", 20, "MANAGED", null, "NONE");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(TENANT, "resource_type", Set.of("BUTTON")))
            .thenReturn(List.of(button));

        assertThat(guard.validateAndResolveSubPermChildren(TENANT, "resource_type", "MENU", List.of("button")))
            .containsExactly(button);

        assertThatThrownBy(() -> guard.validateAndResolveSubPermChildren(TENANT, "resource_type", "MENU", List.of("*")))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("通配符 *");
        assertThatThrownBy(() -> guard.validateAndResolveSubPermChildren(TENANT, "resource_type", "MENU", List.of("MENU")))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("自身");
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(TENANT, "resource_type", Set.of("UNKNOWN_TYPE")))
            .thenReturn(List.of());
        assertThatThrownBy(() -> guard.validateAndResolveSubPermChildren(TENANT, "resource_type", "MENU", List.of("UNKNOWN_TYPE")))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不存在的资源类型").hasMessageContaining("UNKNOWN_TYPE");
        assertThatThrownBy(() -> guard.validateAndResolveSubPermChildren(TENANT, "role_type", "R1", List.of("BUTTON")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("来源服务未变时可跳过启用校验（支持停用服务下改名/迁所有者），变更所有权时仍强校验")
    void validateAndResolveDeclaration_shouldAllowDisabledSourceOnlyWhenNotRequired() {
        when(serviceConfigDomainService.selectByTenantAndServiceCode(TENANT, "hr-service")).thenReturn(null);

        assertThatCode(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", "hr-service", "NONE", null, false)).doesNotThrowAnyException();

        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", "hr-service", "NONE", null, true))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("未注册或未启用");

        // 即使跳过来源启用校验，内部保留来源依然被拒绝
        assertThatThrownBy(() -> guard.validateAndResolveDeclaration(TENANT, "resource_type", "HR_ORG", false,
            "SYNC", "access-service", "NONE", null, false))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("仅系统预置类型");
    }

    // ---- rejectIfDeclarationChangeBlocked ----

    @Test
    @DisplayName("声明变更守卫：系统预置钉死 20056，有行拒改 20056/20081，未变放行不查行数")
    void rejectIfDeclarationChangeBlocked_shouldGuardSystemAndRows() {
        TypeDefinition api = resourceType(1L, "API", 10, "SYNC", "access-service", "NONE");
        api.setIsSystem(true);
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(
            TENANT, api, ResourceTypeOwnershipGuard.Ownership.MANAGED,
            ResourceAssociationDeclaration.NONE, ResourceAssociationDeclaration.NONE))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("API")
            .hasMessageContaining("业务服务维护（access-service）→ IAM 管理员维护")
            .extracting("errorCode").isEqualTo(20056);
        verify(resourceEntityDomainService, never()).hasValidRowsOfType(anyLong(), any());

        TypeDefinition synced = resourceType(2L, "DEMO_FIELD", 7, "SYNC", "example-service", "NONE");
        assertThatCode(() -> guard.rejectIfDeclarationChangeBlocked(
            TENANT, synced, new ResourceTypeOwnershipGuard.Ownership("SYNC", "example-service"),
            ResourceAssociationDeclaration.NONE, ResourceAssociationDeclaration.NONE)).doesNotThrowAnyException();
        verify(resourceEntityDomainService, never()).hasValidRowsOfType(anyLong(), any());

        when(resourceEntityDomainService.hasValidRowsOfType(TENANT, 7)).thenReturn(true);
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(
            TENANT, synced, ResourceTypeOwnershipGuard.Ownership.MANAGED,
            ResourceAssociationDeclaration.NONE, ResourceAssociationDeclaration.NONE))
            .isInstanceOf(BizException.class)
            .extracting("errorCode").isEqualTo(20056);

        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(
            TENANT, synced, new ResourceTypeOwnershipGuard.Ownership("SYNC", "example-service"),
            ResourceAssociationDeclaration.NONE, new ResourceAssociationDeclaration(Mode.EXCLUSIVE, Set.of("REPORT"))))
            .isInstanceOf(BizException.class)
            .extracting("errorCode").isEqualTo(20081);
    }

    // ---- 管理面门禁 & 同步入口门禁 ----

    @Test
    @DisplayName("rejectIfSyncManagedType / rejectIfAnySyncManagedByCodes / rejectIfAnySyncManagedByValues")
    void managementGates_shouldCheckStructuredColumns() {
        TypeDefinition hrOrg = resourceType(1L, "HR_ORG", 5, "SYNC", "hr-service", "NONE");
        TypeDefinition user = resourceType(3L, "USER", 6, "SYNC", "access-service", "NONE");
        TypeDefinition menu = resourceType(2L, "MENU", 1, "MANAGED", null, "NONE");

        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "HR_ORG")).thenReturn(hrOrg);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "USER")).thenReturn(user);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "MENU")).thenReturn(menu);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "GHOST")).thenReturn(null);

        assertThatThrownBy(() -> guard.rejectIfSyncManagedType(TENANT, "HR_ORG"))
            .isInstanceOf(BizException.class).extracting("errorCode").isEqualTo(20055);
        assertThatThrownBy(() -> guard.rejectIfSyncManagedType(TENANT, "USER"))
            .isInstanceOf(BizException.class).hasMessageContaining("系统事实链路维护");
        assertThat(guard.rejectIfSyncManagedType(TENANT, "MENU")).isSameAs(menu);
        assertThat(guard.rejectIfSyncManagedType(TENANT, "GHOST")).isNull();

        when(typeDefinitionMapper.selectByTypeKeyAndCodes(eq(TENANT), eq("resource_type"), any()))
            .thenReturn(List.of(menu));
        Map<String, TypeDefinition> map = guard.rejectIfAnySyncManagedByCodes(TENANT, Set.of("MENU", "GHOST"));
        assertThat(map).containsOnlyKeys("MENU");

        when(typeDefinitionMapper.selectByTypeKeyAndValues(TENANT, "resource_type", Set.of(1, 5)))
            .thenReturn(List.of(menu, hrOrg));
        assertThatThrownBy(() -> guard.rejectIfAnySyncManagedByValues(TENANT, Set.of(1, 5)))
            .isInstanceOf(BizException.class).hasMessageContaining("HR_ORG");
    }

    @Test
    @DisplayName("isSyncEntranceAllowed：校验结构化列所有权及服务注册启用状态")
    void isSyncEntranceAllowed_shouldCheckOwnershipAndServiceStatus() {
        TypeDefinition hrOrg = resourceType(1L, "HR_ORG", 5, "SYNC", "hr-service", "NONE");
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "HR_ORG")).thenReturn(hrOrg);
        when(serviceConfigDomainService.selectByTenantAndServiceCode(TENANT, "hr-service"))
            .thenReturn(serviceConfig("hr-service", 1));
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "hr-service")).isTrue();
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "other-service")).isFalse();

        when(serviceConfigDomainService.selectByTenantAndServiceCode(TENANT, "hr-service"))
            .thenReturn(serviceConfig("hr-service", 0));
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "hr-service")).isFalse();
        verify(serviceConfigDomainService, never()).selectByTenantAndServiceCode(TENANT, "other-service");
    }
}
