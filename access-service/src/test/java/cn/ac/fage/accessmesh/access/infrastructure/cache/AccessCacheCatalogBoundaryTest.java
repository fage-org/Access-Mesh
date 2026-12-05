package cn.ac.fage.accessmesh.access.infrastructure.cache;

import cn.ac.fage.accessmesh.access.engine.service.PermissionAdmissionAppService;
import cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry;
import cn.ac.fage.accessmesh.common.cache.CacheMode;
import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 统一缓存目录与授权安全边界启动校验测试（T-ACCESS-008 / T-ACCESS-039 合一）。
 * <p>
 * 快照链路 6 目录（用户决策 2026-08-21）必须 L2_ONLY 且 TTL=10s（不创建授权 L1）；
 * 操作定义不进缓存（原 OPERATION_PERMISSIONS_BY_TYPE 已随 T-PERM-113 退役）；
 * ORG_VISIBILITY 保持 L2_ONLY 60s（code 于 039 越域归位为 access:org-visibility）；
 * DICT_TYPES 自 AdminCacheCatalog 迁入（code admin:dict-types 不变；T-ACCESS-166 随 L1_L2 模式删除改 L2_ONLY）。
 * YAML 运维覆盖使有效 L2 TTL 超过 10s 时启动失败。
 * 安全预算：上游授权 L2(10s) + Gateway 回源截止(5s) + Gateway L1(15s) ≤ 30s
 * ——后两项上限由 gateway 模块 GatewayCacheBoundaryValidator 强制。
 * </p>
 */
class AccessCacheCatalogBoundaryTest {

    @Test
    void snapshotCatalogs_shouldBeL2OnlyWith10sTtl() {
        CacheCatalogEntry<?>[] catalogs = {
            AccessCacheCatalog.EFFECTIVE_ROLES,
            AccessCacheCatalog.ROLE_PERM_SNAPSHOT,
            AccessCacheCatalog.TYPE_VALUE,
            AccessCacheCatalog.TYPE_CODE,
            AccessCacheCatalog.CONDITION_RULES,
            AccessCacheCatalog.ROLE_MUTEX_RULE
        };
        assertThat(catalogs).hasSize(6);
        for (CacheCatalogEntry<?> catalog : catalogs) {
            assertThat(catalog.getMode())
                .as("快照链路目录 %s 必须为 L2_ONLY（不创建授权 L1）", catalog.getCode())
                .isEqualTo(CacheMode.L2_ONLY);
            assertThat(catalog.getL2Ttl())
                .as("快照链路目录 %s 代码默认 TTL 必须为 10s", catalog.getCode())
                .isEqualTo(Duration.ofSeconds(10));
        }
    }

    @Test
    void nonSnapshotCatalogs_shouldKeepOrdinaryModes() {
        assertThat(AccessCacheCatalog.ORG_VISIBILITY.getMode()).isEqualTo(CacheMode.L2_ONLY);
        assertThat(AccessCacheCatalog.ORG_VISIBILITY.getL2Ttl()).isEqualTo(Duration.ofSeconds(60));
        assertThat(AccessCacheCatalog.DICT_TYPES.getMode()).isEqualTo(CacheMode.L2_ONLY);
        assertThat(AccessCacheCatalog.DICT_TYPES.getL2Ttl()).isEqualTo(Duration.ofMinutes(60));
    }

    /**
     * T-ACCESS-166 缓存模型收敛锁（反射精确集）：access-service 全册目录一律 L2_ONLY——
     * L1_L2 复合模式已从 common 删除，新增目录若带回本地副本（L1_ONLY）即红：
     * 本地缓存会造成跨实例旧数据，失效不再有跨实例 L1 广播兜底。
     */
    @Test
    void allAccessCatalogs_shouldBeL2Only() {
        Set<CacheMode> modes = Arrays.stream(AccessCacheCatalog.class.getFields())
            .filter(field -> field.getType() == CacheCatalogEntry.class)
            .map(field -> ((CacheCatalogEntry<?>) readEntry(field)).getMode())
            .collect(Collectors.toUnmodifiableSet());
        assertThat(modes).isEqualTo(Set.of(CacheMode.L2_ONLY));
    }

    @Test
    void orgVisibilityCode_shouldBeRelocatedToAccessPrefix() {
        // T-ACCESS-039 越域归位回归锁：原 admin:org-visibility（越域）→ access:org-visibility
        assertThat(AccessCacheCatalog.ORG_VISIBILITY.getCode()).isEqualTo("access:org-visibility");
    }

    @Test
    void dictTypesCode_shouldSurviveCatalogMergeUnchanged() {
        // T-ACCESS-039 合一回归锁：DICT_TYPES 自 AdminCacheCatalog 迁入，code 不变
        // （L1 容量形态断言随 T-ACCESS-166 删除 L1_L2 模式退役——L2_ONLY 目录无本地容量）
        assertThat(AccessCacheCatalog.DICT_TYPES.getCode()).isEqualTo("admin:dict-types");
    }

    @Test
    void mergedCatalog_codesShouldBeDistinct() {
        // 单册合一回归锁（双向，T-ACCESS-054 收紧为反射精确集）：反射枚举全部
        // CacheCatalogEntry 公共常量，条目集合必须与期望八条逐一相等——新增/删除条目
        // 不更新本锁即红（防 code 撞车，也防 Q-006 式 evict-only 别名滞留或悄悄回归；
        // perm:operation-permissions-by-type 已随 T-PERM-113 退役，若再现本锁即红）
        Set<String> expected = Set.of(
            "perm:effective-roles", "perm:role-perm-snapshot", "perm:type-value",
            "perm:type-code", "perm:condition-rules", "perm:role-mutex-rule",
            "access:org-visibility", "admin:dict-types");
        Set<String> actual = Arrays.stream(AccessCacheCatalog.class.getFields())
            .filter(field -> field.getType() == CacheCatalogEntry.class)
            .map(field -> readCode(field))
            .collect(Collectors.toUnmodifiableSet());
        assertThat(actual).isEqualTo(expected);
    }

    private CacheCatalogEntry<?> readEntry(Field field) {
        try {
            return (CacheCatalogEntry<?>) field.get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("无法读取 AccessCacheCatalog 常量: " + field.getName(), e);
        }
    }

    private String readCode(Field field) {
        return readEntry(field).getCode();
    }

    @Test
    void validator_shouldPassWithDefaultProperties() {
        PermCacheBoundaryValidator validator = new PermCacheBoundaryValidator(new CacheProperties());
        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void validator_shouldFailWhenYamlOverrideExceeds10s() {
        CacheProperties properties = new CacheProperties();
        CacheProperties.CatalogOverride override = new CacheProperties.CatalogOverride();
        override.setL2Ttl(Duration.ofSeconds(11));
        properties.getCatalogs().put("perm:effective-roles", override);

        PermCacheBoundaryValidator validator = new PermCacheBoundaryValidator(properties);
        assertThatThrownBy(validator::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("perm:effective-roles");
    }

    @Test
    void validator_shouldFailWhenAnySnapshotCatalogOverridden() {
        CacheProperties properties = new CacheProperties();
        CacheProperties.CatalogOverride override = new CacheProperties.CatalogOverride();
        override.setL2Ttl(Duration.ofSeconds(30));
        properties.getCatalogs().put("perm:role-perm-snapshot", override);

        PermCacheBoundaryValidator validator = new PermCacheBoundaryValidator(properties);
        assertThatThrownBy(validator::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("perm:role-perm-snapshot");
    }

    @Test
    void validator_shouldDetectLegacyOrgVisibilityOverrideAsUnknownKey() {
        // Q-006（T-ACCESS-048）：T-ACCESS-039 改名后 Nacos 残留的 admin:org-visibility 覆盖键
        // 必须被识别为未知 code——别名条目已删除（T-ACCESS-054），旧 code 不在册内即天然未知，
        // 对旧 code 的残留覆盖恰是要暴露对象（保留：改库/Nacos 残留仍可能存在）
        CacheProperties properties = new CacheProperties();
        CacheProperties.CatalogOverride override = new CacheProperties.CatalogOverride();
        override.setL2Ttl(Duration.ofSeconds(60));
        properties.getCatalogs().put("admin:org-visibility", override);

        PermCacheBoundaryValidator validator = new PermCacheBoundaryValidator(properties);
        assertThat(validator.detectUnknownOverrideKeys())
            .containsExactly("admin:org-visibility");
        // 未知覆盖键只告警不阻断启动
        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void validator_shouldAcceptKnownCatalogOverrideKeys() {
        // 全部册内 code（含改名后的 access:org-visibility）的覆盖键不误报
        CacheProperties properties = new CacheProperties();
        CacheProperties.CatalogOverride override = new CacheProperties.CatalogOverride();
        override.setL2Ttl(Duration.ofSeconds(60));
        properties.getCatalogs().put("access:org-visibility", override);
        properties.getCatalogs().put("admin:dict-types", override);

        PermCacheBoundaryValidator validator = new PermCacheBoundaryValidator(properties);
        assertThat(validator.detectUnknownOverrideKeys()).isEmpty();
    }

    @Test
    void safetyBudget_shouldStayWithin30Seconds() {
        // 上游授权 L2 10s + Gateway 回源截止 5s + Gateway L1 15s ≤ 30s（第一阶段固定）
        Duration budget = PermCacheBoundaryValidator.MAX_SNAPSHOT_L2_TTL
            .plus(Duration.ofSeconds(5))
            .plus(Duration.ofSeconds(15));
        assertThat(budget).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void snapshotStalenessEquation_shouldStayWithinWorstCaseBound() {
        // T-ACCESS-060 边界推导方程（按新准入依赖面重推导）：事实族 L2 陈旧(≤10s) +
        // 快照有效期(SNAPSHOT_TTL) ≤ 30s 最坏陈旧目标；操作定义/条件规则原文/路由映射/
        // 服务配置均为构建期新鲜库读不占预算。启动校验器同式断言（未来调大任一常量即启动失败）
        assertThat(PermissionAdmissionAppService.SNAPSHOT_TTL).isEqualTo(Duration.ofSeconds(15));
        assertThat(PermCacheBoundaryValidator.MAX_SNAPSHOT_L2_TTL
                .plus(PermissionAdmissionAppService.SNAPSHOT_TTL))
            .isLessThanOrEqualTo(PermCacheBoundaryValidator.MAX_WORST_CASE_STALENESS);
    }
}
