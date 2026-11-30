package cn.ac.fage.accessmesh.access.type.service.domain;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.resource.service.domain.ServiceConfigDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;

/**
 * {@link ResourceTypeOwnershipGuard} 单元测试（T-PERM-052 类型级所有权）。
 */
@ExtendWith(MockitoExtension.class)
class ResourceTypeOwnershipGuardTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "{\"associationMode\":\"UNKNOWN\"}",
        "{\"associationMode\":null}",
        "{\"associationMode\":\"SHARED\"}",
        "{\"associationMode\":\"NONE\",\"associationParentTypeCodes\":[\"REPORT\"]}",
        "{\"associationMode\":\"EXCLUSIVE\",\"associationParentTypeCodes\":[\"REPORT\"]}",
        "{\"associationMode\":\"SHARED\",\"associationParentTypeCodes\":[]}",
        "{\"associationMode\":\"SHARED\",\"associationParentTypeCodes\":[\"REPORT\",\"REPORT\"]}"
    })
    void shouldRejectInvalidAssociationDeclarations(String extra) {
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "FIELD", extra, false))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectAssociationDeclarationsOnOtherTypeKinds() {
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "role_type", "CUSTOM",
            "{\"associationMode\":\"SHARED\",\"associationParentTypeCodes\":[\"REPORT\"]}", false))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static final Long TENANT = 1L;

    @Mock
    private cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper typeDefinitionMapper;
    @Mock
    private ServiceConfigDomainService serviceConfigMapper;
    @Mock
    private ResourceEntityDomainService resourceEntityDomainService;

    private ResourceTypeOwnershipGuard guard;

    @BeforeEach
    void setUp() {
        guard = new ResourceTypeOwnershipGuard(typeDefinitionMapper, serviceConfigMapper,
                resourceEntityDomainService, JsonMapper.builder().configureForJackson2().build());
    }

    private static TypeDefinition resourceType(Long id, String code, Integer value, String extra) {
        TypeDefinition td = new TypeDefinition();
        td.setId(id);
        td.setTenantId(TENANT);
        td.setTypeKey("resource_type");
        td.setTypeCode(code);
        td.setTypeValue(value);
        td.setExtra(extra);
        return td;
    }

    // ---- parseOwnership ----

    @Test
    @DisplayName("extra 空/缺键/损坏 JSON → 缺省 MANAGED（fail-closed：外部同步拒绝、管理面可写）")
    void parseOwnership_shouldDefaultToManaged() {
        assertThat(guard.parseOwnership(null).managedMode()).isEqualTo(ResourceTypeOwnershipGuard.MODE_MANAGED);
        assertThat(guard.parseOwnership("  ").managedMode()).isEqualTo(ResourceTypeOwnershipGuard.MODE_MANAGED);
        assertThat(guard.parseOwnership("{\"k\":1}").managedMode()).isEqualTo(ResourceTypeOwnershipGuard.MODE_MANAGED);
        assertThat(guard.parseOwnership("not-json").managedMode()).isEqualTo(ResourceTypeOwnershipGuard.MODE_MANAGED);
        // mode 非字符串：损坏声明同样回落 MANAGED
        assertThat(guard.parseOwnership("{\"managedMode\":1}").managedMode())
                .isEqualTo(ResourceTypeOwnershipGuard.MODE_MANAGED);
    }

    @Test
    @DisplayName("结构损坏声明一律回退 MANAGED（codex 四轮复评 P1）：非法 mode/SYNC 非文本或空白或含首尾空白来源/MANAGED 携带来源")
    void parseOwnership_shouldFallBackToManagedOnStructurallyCorruptDeclarations() {
        cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard.Ownership managed =
                ResourceTypeOwnershipGuard.Ownership.MANAGED;
        assertThat(guard.parseOwnership("{\"managedMode\":\"BROKEN\"}")).isEqualTo(managed);
        // SYNC 携带非文本来源：旧实现解析成无来源 SYNC——同步来源不匹配被拒、管理面 20055、
        // 20056 行数守卫又阻止修复 = 零 writer 锁死；回退 MANAGED 即可恢复
        assertThat(guard.parseOwnership("{\"managedMode\":\"SYNC\",\"syncSourceService\":123}")).isEqualTo(managed);
        assertThat(guard.parseOwnership("{\"managedMode\":\"SYNC\"}")).isEqualTo(managed);
        assertThat(guard.parseOwnership("{\"managedMode\":\"SYNC\",\"syncSourceService\":\"  \"}")).isEqualTo(managed);
        assertThat(guard.parseOwnership("{\"managedMode\":\"SYNC\",\"syncSourceService\":\" hr-service \"}")).isEqualTo(managed);
        // MANAGED 携带来源：结构非法（保存侧同款拒绝），读取侧按纯 MANAGED
        assertThat(guard.parseOwnership("{\"managedMode\":\"MANAGED\",\"syncSourceService\":\"hr-service\"}")).isEqualTo(managed);
        // codex 五轮复评 P1：超长来源（>service_code 列宽 128）不可能匹配任何注册服务——
        // 视为有效 SYNC 会重现零 writer 锁死（同步拒+管理面 20055+20056 阻修复）
        String oversizedSource = "hr-" + "x".repeat(127);
        assertThat(guard.parseOwnership("{\"managedMode\":\"SYNC\",\"syncSourceService\":\"" + oversizedSource + "\"}"))
                .isEqualTo(managed);
        // codex 五轮复评 P2：仅来源无 mode / 已知键显式 null（均为保存侧拒绝形态）读取侧同样回退
        assertThat(guard.parseOwnership("{\"syncSourceService\":\"hr-service\"}")).isEqualTo(managed);
        assertThat(guard.parseOwnership("{\"managedMode\":null}")).isEqualTo(managed);
        assertThat(guard.parseOwnership("{\"managedMode\":\"MANAGED\",\"syncSourceService\":null}")).isEqualTo(managed);

        // 损坏声明 + 类型下有行：可经 update 修复（旧声明解析为 MANAGED，与新声明未变更，
        // 不触发行数守卫——旧实现下 20056 拒绝修复，类型永久锁死）
        TypeDefinition hrOrg = resourceType(1L, "HR_ORG", 5,
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":123}");
        assertThatCode(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, hrOrg,
                "{\"managedMode\":\"MANAGED\"}")).doesNotThrowAnyException();
        verify(resourceEntityDomainService, never()).hasValidRowsOfType(anyLong(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("SYNC 声明解析出 mode 与来源；syncOwnedBy 按来源精确匹配")
    void parseOwnership_shouldParseSyncDeclaration() {
        ResourceTypeOwnershipGuard.Ownership ownership = guard.parseOwnership(
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}");
        assertThat(ownership.managedMode()).isEqualTo(ResourceTypeOwnershipGuard.MODE_SYNC);
        assertThat(ownership.syncOwnedBy("hr-service")).isTrue();
        assertThat(ownership.syncOwnedBy("other-service")).isFalse();
        assertThat(guard.parseOwnership("{\"k\":1}").syncOwnedBy("hr-service")).isFalse();
    }

    // ---- resolveTypeOwnership / 管理面门禁 ----

    @Test
    @DisplayName("rejectIfSyncManagedType：SYNC 类型 → 20055；MANAGED/类型不存在 → 放行")
    void rejectIfSyncManagedType_shouldThrowOnlyForSyncOwned() {
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "HR_ORG"))
                .thenReturn(resourceType(1L, "HR_ORG", 5,
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}"));
        TypeDefinition menu = resourceType(2L, "MENU", 1, null);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "MENU"))
                .thenReturn(menu);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "GHOST"))
                .thenReturn(null);

        assertThatThrownBy(() -> guard.rejectIfSyncManagedType(TENANT, "HR_ORG"))
                .isInstanceOf(BizException.class)
                .extracting("errorCode")
                .isEqualTo(20055);
        // codex 三轮复评 P1-2（写路径权威化）：通过时返回库内直查的类型权威行、类型不存在返回 null
        assertThat(guard.rejectIfSyncManagedType(TENANT, "MENU")).isSameAs(menu);
        // 类型不存在不在此拦截（存在性由调用方 fail-closed 负责，门禁只按声明判定）
        assertThat(guard.rejectIfSyncManagedType(TENANT, "GHOST")).isNull();
    }

    @Test
    @DisplayName("rejectIfAnySyncManagedByCodes：返回码→类型权威行映射（codex 三轮复评 P1-2 写路径权威化）")
    void rejectIfAnySyncManagedByCodes_shouldReturnAuthoritativeTypeMap() {
        TypeDefinition menu = resourceType(2L, "MENU", 1, null);
        when(typeDefinitionMapper.selectByTypeKeyAndCodes(eq(TENANT), eq("resource_type"),
                org.mockito.ArgumentMatchers.any())).thenReturn(List.of(menu));

        java.util.Map<String, TypeDefinition> result =
                guard.rejectIfAnySyncManagedByCodes(TENANT, Set.of("MENU", "GHOST"));

        // 请求码含不存在的 GHOST：映射只含实际查到的类型，缺失码由调用方走存在性错误路径
        assertThat(result).hasSize(1).containsEntry("MENU", menu);
    }

    @Test
    @DisplayName("rejectIfAnySyncManagedByValues：类型值批量判定，任一 SYNC → 20055（级联删除守卫）")
    void rejectIfAnySyncManagedByValues_shouldThrowWhenAnySyncOwned() {
        when(typeDefinitionMapper.selectByTypeKeyAndValues(TENANT, "resource_type", Set.of(1, 7)))
                .thenReturn(List.of(
                        resourceType(2L, "MENU", 1, null),
                        resourceType(8L, "BI_MENU", 7,
                                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"bi-service\"}")));

        assertThatThrownBy(() -> guard.rejectIfAnySyncManagedByValues(TENANT, Set.of(1, 7)))
                .isInstanceOf(BizException.class)
                .extracting("errorCode")
                .isEqualTo(20055)
                .isNotNull();
        // message 列明类型码，便于排障
        assertThatThrownBy(() -> guard.rejectIfAnySyncManagedByValues(TENANT, Set.of(1, 7)))
                .hasMessageContaining("BI_MENU");
    }

    @Test
    @DisplayName("rejectIfAnySyncManagedByCodes：空集合不查库")
    void rejectIfAnySyncManagedByCodes_shouldSkipWhenEmpty() {
        guard.rejectIfAnySyncManagedByCodes(TENANT, java.util.Set.of());
        verify(typeDefinitionMapper, never()).selectByTypeKeyAndCodes(anyLong(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    // ---- validateExtraDeclaration（保存边界） ----

    @Test
    @DisplayName("声明校验：SYNC+已注册来源 → 通过；MANAGED 显式 → 通过；无声明 → 通过")
    void validateExtraDeclaration_shouldAcceptValidDeclarations() {
        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service"))
                .thenReturn(serviceConfig(1, 0L));

        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}", false))
                .doesNotThrowAnyException();
        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"MANAGED\"}", false)).doesNotThrowAnyException();
        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG", "{\"k\":1}", false))
                .doesNotThrowAnyException();
        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG", null, false))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("声明校验：非 resource_type 携带声明键 / 非法 mode / SYNC 缺来源 / 来源未注册 / MANAGED 携带来源 / 非法 JSON → 拒绝")
    void validateExtraDeclaration_shouldRejectInvalidDeclarations() {
        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service")).thenReturn(null);

        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "group_type", "G1",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"AUTO\"}", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"SYNC\"}", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未注册");
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"MANAGED\",\"syncSourceService\":\"hr-service\"}", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG", "not-json", false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("声明校验（codex 二轮复评 P2/存疑定案）：来源停用或状态缺失、保留内部来源 admin-service、已知键显式 null → 拒绝")
    void validateExtraDeclaration_shouldRejectDisabledReservedOrNullSources() {
        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service"))
                .thenReturn(serviceConfig(0, 0L), serviceConfig(null, 0L));
        // status=0（停用）：与运行时入口同规则，仅注册非空会保存出无人可写的锁死类型
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未启用");
        // status=null（历史行状态缺失）同样拒绝
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}", false))
                .isInstanceOf(IllegalArgumentException.class);
        // 保留内部来源（admin-service）：运行时 rejectInternalSourceService 拒绝其冒充，声明=锁死
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "USER",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"admin-service\"}", true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("保留内部来源");
        // 已知键显式 null：与「清除声明=删除键」语义歧义，保存边界 fail-closed（未知键仍开放）
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":null}", false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"MANAGED\",\"syncSourceService\":null}", false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- rejectIfDeclarationChangeBlocked（无有效行才可改） ----

    @Test
    @DisplayName("声明变更 + 类型下有有效行 → 20056；无行 → 放行；声明未变 → 不查行数直接放行")
    void rejectIfDeclarationChangeBlocked_shouldGuardRowExistence() {
        TypeDefinition hrOrg = resourceType(1L, "HR_ORG", 5,
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}");

        // 声明未变（含其余键差异）→ 不查行数放行（先于任何变更路径调用，never 断言才成立）
        assertThatCode(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, hrOrg,
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\",\"k\":1}"))
                .doesNotThrowAnyException();
        verify(resourceEntityDomainService, never()).hasValidRowsOfType(anyLong(),
                org.mockito.ArgumentMatchers.any());

        when(resourceEntityDomainService.hasValidRowsOfType(TENANT, 5)).thenReturn(true);
        // SYNC → MANAGED（有行）拒绝
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, hrOrg,
                "{\"managedMode\":\"MANAGED\"}"))
                .isInstanceOf(BizException.class)
                .extracting("errorCode")
                .isEqualTo(20056);
        // 删键隐式切回 MANAGED 同样拒绝
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, hrOrg, "{\"k\":1}"))
                .isInstanceOf(BizException.class)
                .extracting("errorCode")
                .isEqualTo(20056);

        // 非 resource_type 不受守卫
        TypeDefinition groupType = new TypeDefinition();
        groupType.setId(2L);
        groupType.setTenantId(TENANT);
        groupType.setTypeKey("group_type");
        groupType.setTypeCode("G1");
        groupType.setTypeValue(1);
        assertThatCode(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, groupType, "{\"k\":2}"))
                .doesNotThrowAnyException();

        // 无有效行（hasValidRowsOfType=false）→ 放行（无行才可改的正向路径）
        when(resourceEntityDomainService.hasValidRowsOfType(TENANT, 5)).thenReturn(false);
        assertThatCode(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, hrOrg,
                "{\"managedMode\":\"MANAGED\"}")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("声明变更 + is_system 系统预置类型 → 一律 20056 钉死，先于行数判定（codex 二轮复评 P1-1）")
    void rejectIfDeclarationChangeBlocked_shouldPinSystemTypes() {
        TypeDefinition user = new TypeDefinition();
        user.setId(3L);
        user.setTenantId(TENANT);
        user.setTypeKey("resource_type");
        user.setTypeCode("USER");
        user.setTypeValue(6);
        user.setIsSystem(true);
        user.setExtra("{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\"}");

        // 空类型翻转同样拒绝：事实链路类型翻转后事实写入方照旧写即双 writer
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, user,
                "{\"managedMode\":\"MANAGED\"}"))
                .isInstanceOf(BizException.class)
                .extracting("errorCode")
                .isEqualTo(20056);
        verify(resourceEntityDomainService, never()).hasValidRowsOfType(anyLong(),
                org.mockito.ArgumentMatchers.any());
    }

    // ---- 内部来源声明（2026-09-05 补充定案：事实链路四类型收编） ----

    @Test
    @DisplayName("内部来源豁免：is_system 类型可声明 SYNC+access-service（无需服务注册行）；非 is_system 拒绝")
    void validateExtraDeclaration_shouldCarveOutInternalSource() {
        String internal = "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\"}";

        // is_system 预置类型：豁免通过（access-service 不是 service_config 注册行）
        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "USER", internal, true))
                .doesNotThrowAnyException();
        // 非 is_system（API create 恒 false / 租户自定义类型）：拒绝——防自定义类型锁死成无人写入的孤岛
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "USER", internal, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("仅系统预置类型");
    }

    // ---- 评审批次（2026-09-05）：入口服务状态校验 / 首尾空白 / API 类型禁 SYNC ----

    private cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig serviceConfig(Integer status, Long deleteFlag) {
        cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig config =
                new cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig();
        config.setTenantId(TENANT);
        config.setServiceCode("hr-service");
        config.setStatus(status);
        config.setDeleteFlag(deleteFlag);
        return config;
    }

    @Test
    @DisplayName("isSyncEntranceAllowed：服务未注册/已软删（查询谓词不可见）/已停用 → 拒；注册+启用 → 放行（评审 P1）")
    void isSyncEntranceAllowed_shouldCheckServiceRegistrationAndStatus() {
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "HR_ORG"))
                .thenReturn(resourceType(1L, "HR_ORG", 5,
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}"));

        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service"))
                .thenReturn(serviceConfig(1, 0L));
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "hr-service")).isTrue();

        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service"))
                .thenReturn(serviceConfig(0, 0L));
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "hr-service")).isFalse();

        // 已软删：selectByTenantAndServiceCode 查询谓词（delete_flag=0）不返回软删行，
        // 域服务视角同未注册（T-PERM-079 判据收敛后守卫不再重复判 deleteFlag——死分支）
        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service"))
                .thenReturn(null);
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "hr-service")).isFalse();

        when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, "hr-service"))
                .thenReturn(null);
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "hr-service")).isFalse();
    }

    @Test
    @DisplayName("isSyncEntranceAllowed：类型不存在 / MANAGED / 来源不匹配 → 拒（不查服务配置）")
    void isSyncEntranceAllowed_shouldRejectOnTypeDeclarationMismatch() {
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "GHOST"))
                .thenReturn(null);
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "MENU"))
                .thenReturn(resourceType(2L, "MENU", 1, null));
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "HR_ORG"))
                .thenReturn(resourceType(1L, "HR_ORG", 5,
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}"));

        assertThat(guard.isSyncEntranceAllowed(TENANT, "GHOST", "hr-service")).isFalse();
        assertThat(guard.isSyncEntranceAllowed(TENANT, "MENU", "hr-service")).isFalse();
        assertThat(guard.isSyncEntranceAllowed(TENANT, "HR_ORG", "other-service")).isFalse();
        verify(serviceConfigMapper, never()).selectByTenantAndServiceCode(anyLong(), anyString());
    }

    @Test
    @DisplayName("声明校验：来源含首尾空白 → 拒绝（校验按 trim、运行时按原值匹配，空白会锁死类型）")
    void validateExtraDeclaration_shouldRejectPaddedSourceService() {
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\" hr-service \"}", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("首尾空白");
    }

    @Test
    @DisplayName("声明校验：API 类型禁止经接口声明 SYNC（所有权由种子钉死，T-PERM-069；事实入口 service-config 通道）")
    void validateExtraDeclaration_shouldRejectSyncOnApiType() {
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "API",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("API 类型");
    }

    @Test
    @DisplayName("T-PERM-069 外评处置：API 种子同款声明等值回写放行（get-then-update 原样回传不误报 20044；对齐 USER 系统类型先例，有效变更由 20056 钉死）")
    void validateExtraDeclaration_shouldAllowApiSeedEchoResubmission() {
        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "API",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\",\"k\":1}", true))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("T-PERM-069 外评处置：API 种子同款声明在非系统类型形态（create 恒 false）仍拒——内部来源仅系统预置类型可声明")
    void validateExtraDeclaration_shouldRejectApiInternalSourceOnCreate() {
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "API",
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\"}", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("仅系统预置类型");
    }

    @Test
    @DisplayName("内部来源类型的 20055 message 指向事实链路管理入口（区别于外部来源「到来源系统操作」）")
    void rejectIfSyncManagedType_shouldDistinguishInternalSourceMessage() {
        when(typeDefinitionMapper.selectByTypeKeyAndCode(TENANT, "resource_type", "USER"))
                .thenReturn(resourceType(1L, "USER", 6,
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\"}"));

        assertThatThrownBy(() -> guard.rejectIfSyncManagedType(TENANT, "USER"))
                .isInstanceOf(BizException.class)
                .extracting("errorCode")
                .isEqualTo(20055)
                .isNotNull();
        assertThatThrownBy(() -> guard.rejectIfSyncManagedType(TENANT, "USER"))
                .hasMessageContaining("系统事实链路维护");
    }

    // ---- 所有权声明结构规则（T-PERM-126：保存边界与读取侧共用同一解析） ----

    /**
     * 结构样本与期望：读取侧期望声明（结构不合法时为回退值 MANAGED）、保存侧期望拒绝原因（null=结构通过）。
     * 保存侧以 resource_type、系统预置类型、来源服务已注册启用为前提，只看结构规则；同时违反多条规则时，
     * 保存侧报出的是既有报出顺序下的首条原因（维护方先于来源，来源形态先于「来源仅随 SYNC」）。
     */
    static Stream<Arguments> declarationStructureSamples() {
        String explicitNull = "managedMode/syncSourceService 不接受显式 null（清除声明请删除键）";
        String sourceOnlyWithSync = "syncSourceService 仅在 managedMode=SYNC 时允许携带";
        String padded = "syncSourceService 不能含首尾空白（校验按 trim 值、运行时按原值精确匹配，会造出无人可同步的类型）";
        String oversized = "hr-" + "x".repeat(127);
        ResourceTypeOwnershipGuard.Ownership managed = ResourceTypeOwnershipGuard.Ownership.MANAGED;
        return Stream.of(
                // 合法：读取侧解析出声明值，保存侧通过
                Arguments.of("无声明键", "{}", managed, null),
                Arguments.of("仅未知键", "{\"k\":1}", managed, null),
                Arguments.of("MANAGED", "{\"managedMode\":\"MANAGED\"}", managed, null),
                Arguments.of("SYNC 带来源", "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"hr-service\"}",
                        syncOwnership("hr-service"), null),
                Arguments.of("SYNC 带种子同款内部来源",
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\"}",
                        syncOwnership("access-service"), null),
                Arguments.of("来源恰为 128 字符",
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"" + "h".repeat(128) + "\"}",
                        syncOwnership("h".repeat(128)), null),
                // 不合法：保存侧拒绝，读取侧回退 MANAGED
                Arguments.of("维护方显式 null", "{\"managedMode\":null}", managed, explicitNull),
                Arguments.of("来源显式 null", "{\"managedMode\":\"SYNC\",\"syncSourceService\":null}", managed, explicitNull),
                Arguments.of("仅有来源没有维护方", "{\"syncSourceService\":\"hr-service\"}", managed, sourceOnlyWithSync),
                Arguments.of("维护方不是字符串", "{\"managedMode\":1}", managed, "extra.managedMode 必须为字符串"),
                Arguments.of("维护方取值超出范围", "{\"managedMode\":\"AUTO\"}", managed,
                        "extra.managedMode 仅允许 MANAGED/SYNC: AUTO"),
                Arguments.of("MANAGED 带来源", "{\"managedMode\":\"MANAGED\",\"syncSourceService\":\"hr-service\"}",
                        managed, sourceOnlyWithSync),
                Arguments.of("SYNC 缺来源", "{\"managedMode\":\"SYNC\"}", managed,
                        "managedMode=SYNC 必须携带 syncSourceService"),
                Arguments.of("来源为空白", "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"  \"}", managed,
                        "syncSourceService 不能为空白"),
                Arguments.of("来源含首尾空白", "{\"managedMode\":\"SYNC\",\"syncSourceService\":\" hr-service \"}",
                        managed, padded),
                Arguments.of("来源超过 128 个字符",
                        "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"" + oversized + "\"}", managed,
                        "extra.syncSourceService 长度超过 128"),
                Arguments.of("来源不是字符串", "{\"managedMode\":\"SYNC\",\"syncSourceService\":123}", managed,
                        "extra.syncSourceService 必须为字符串"),
                // 同时违反多条：保存侧报出既有顺序下的首条原因
                Arguments.of("维护方与来源都不是字符串", "{\"managedMode\":1,\"syncSourceService\":123}", managed,
                        "extra.managedMode 必须为字符串"),
                Arguments.of("维护方超出范围且来源不是字符串", "{\"managedMode\":\"AUTO\",\"syncSourceService\":123}",
                        managed, "extra.managedMode 仅允许 MANAGED/SYNC: AUTO"),
                Arguments.of("无维护方且来源不是字符串", "{\"syncSourceService\":123}", managed,
                        "extra.syncSourceService 必须为字符串"),
                Arguments.of("无维护方且来源为空白", "{\"syncSourceService\":\"  \"}", managed,
                        "syncSourceService 不能为空白"),
                Arguments.of("MANAGED 带空白来源", "{\"managedMode\":\"MANAGED\",\"syncSourceService\":\"  \"}",
                        managed, "syncSourceService 不能为空白"),
                Arguments.of("MANAGED 带含首尾空白的来源",
                        "{\"managedMode\":\"MANAGED\",\"syncSourceService\":\" hr-service \"}", managed, padded),
                Arguments.of("MANAGED 带超长来源",
                        "{\"managedMode\":\"MANAGED\",\"syncSourceService\":\"" + oversized + "\"}", managed,
                        "extra.syncSourceService 长度超过 128"));
    }

    private static ResourceTypeOwnershipGuard.Ownership syncOwnership(String sourceService) {
        return new ResourceTypeOwnershipGuard.Ownership(ResourceTypeOwnershipGuard.MODE_SYNC, sourceService);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("declarationStructureSamples")
    void declarationStructure_shouldAgreeBetweenSaveAndRead(String sample, String extra,
                                                            ResourceTypeOwnershipGuard.Ownership expectedRead,
                                                            String expectedSaveReason) {
        // 合法 SYNC 声明的保存侧引用校验要查来源服务注册状态；其余样本不查
        lenient().when(serviceConfigMapper.selectByTenantAndServiceCode(anyLong(), anyString()))
                .thenReturn(serviceConfig(1, 0L));

        if (expectedSaveReason == null) {
            assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG", extra, true))
                    .doesNotThrowAnyException();
        } else {
            assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG", extra, true))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(expectedSaveReason);
        }
        assertThat(guard.parseOwnership(extra)).isEqualTo(expectedRead);
        if (expectedSaveReason == null && ResourceTypeOwnershipGuard.MODE_SYNC.equals(expectedRead.managedMode())
                && !"access-service".equals(expectedRead.syncSourceService())) {
            // 保存侧拿去核对注册状态的来源，就是读取侧解析出的来源
            verify(serviceConfigMapper).selectByTenantAndServiceCode(TENANT, expectedRead.syncSourceService());
        }
    }

    @Test
    @DisplayName("保存侧报出顺序：关联声明 → 显式 null → 类型种类限定 → 其余结构原因；未携带声明键不涉及类型种类限定")
    void validateExtraDeclaration_shouldKeepRejectionOrderAroundTypeKind() {
        String typeKindOnly = "managedMode/syncSourceService 仅适用于 type_key=resource_type 的类型";
        // 非 resource_type 携带结构合法的声明 → 类型种类限定
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "role_type", "CUSTOM",
                "{\"managedMode\":\"MANAGED\"}", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(typeKindOnly);
        // 同时显式 null → 显式 null 先于类型种类限定
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "role_type", "CUSTOM",
                "{\"managedMode\":null}", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不接受显式 null");
        // 同时违反其余结构规则 → 类型种类限定先于结构原因
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "role_type", "CUSTOM",
                "{\"managedMode\":1}", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(typeKindOnly);
        // 未携带声明键 → 不涉及类型种类限定
        assertThatCode(() -> guard.validateExtraDeclaration(TENANT, "role_type", "CUSTOM", "{\"k\":1}", false))
                .doesNotThrowAnyException();
        // 同时违反关联声明 → 关联声明校验先于所有权结构校验
        assertThatThrownBy(() -> guard.validateExtraDeclaration(TENANT, "resource_type", "HR_ORG",
                "{\"associationMode\":\"UNKNOWN\",\"managedMode\":null}", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未知 associationMode");
    }

    @Test
    @DisplayName("20056 提示为可读文本：含类型编码与变更前后的维护方、来源，不含记录默认文本")
    void rejectIfDeclarationChangeBlocked_shouldDescribeChangeInReadableText() {
        TypeDefinition api = resourceType(1L, "API", 10,
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"access-service\"}");
        api.setIsSystem(true);
        when(resourceEntityDomainService.hasValidRowsOfType(TENANT, 7)).thenReturn(true);
        TypeDefinition syncedField = resourceType(2L, "DEMO_FIELD", 7,
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"example-service\"}");
        TypeDefinition managedField = resourceType(3L, "HR_FIELD", 7, "{\"managedMode\":\"MANAGED\"}");

        // 系统预置类型：业务服务维护 → IAM 管理员维护
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, api, "{\"managedMode\":\"MANAGED\"}"))
                .isInstanceOf(BizException.class)
                .hasMessageNotContaining("Ownership[")
                .hasMessageContaining("API")
                .hasMessageContaining("业务服务维护（access-service）→ IAM 管理员维护")
                .extracting("errorCode").isEqualTo(20056);
        // 自定义类型且类型下有有效资源行：业务服务维护 → IAM 管理员维护
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, syncedField,
                "{\"managedMode\":\"MANAGED\"}"))
                .isInstanceOf(BizException.class)
                .hasMessageNotContaining("Ownership[")
                .hasMessageContaining("DEMO_FIELD")
                .hasMessageContaining("业务服务维护（example-service）→ IAM 管理员维护")
                .extracting("errorCode").isEqualTo(20056);
        // 反向：IAM 管理员维护 → 业务服务维护
        assertThatThrownBy(() -> guard.rejectIfDeclarationChangeBlocked(TENANT, managedField,
                "{\"managedMode\":\"SYNC\",\"syncSourceService\":\"example-service\"}"))
                .isInstanceOf(BizException.class)
                .hasMessageNotContaining("Ownership[")
                .hasMessageContaining("HR_FIELD，IAM 管理员维护")
                .hasMessageContaining("业务服务维护（example-service）")
                .extracting("errorCode").isEqualTo(20056);
    }
}
