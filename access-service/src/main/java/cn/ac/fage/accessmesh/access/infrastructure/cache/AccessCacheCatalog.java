package cn.ac.fage.accessmesh.access.infrastructure.cache;

import cn.ac.fage.accessmesh.access.platform.dto.resp.DictTypeResp;
import cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry;
import cn.ac.fage.accessmesh.common.cache.CacheMode;
import cn.ac.fage.accessmesh.common.cache.TypeRef;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * access-service 统一缓存目录（T-ACCESS-039 合一）
 * <p>
 * 原 AdminCacheCatalog / PermCacheCatalog 两册合一为单册（2026-09-13 定案）：
 * 全部条目 mode/TTL 零改动；`admin:org-visibility` 越域命名归位为
 * `access:org-visibility`——该条目读写在 org 能力、失效由权限变更触发，
 * 跨能力归属取服务级前缀；空库无存量键迁移负担（L2 键随 TTL 自然消亡），
 * 不做兼容双读。改名过渡期的 evict-only 别名（Q-006，T-ACCESS-048）已随滚动发布
 * 窗口关闭整体删除（T-ACCESS-054，2026-09-24 用户确认无旧构建实例在跑）。
 * TTL 为 {@link Duration} 秒级精度。
 * </p>
 *
 * <h3>目录清单（T-ACCESS-008 定案形态，039 合一维持；OPERATION_PERMISSIONS_BY_TYPE 已随
 * T-PERM-113 退役——普通判定复用请求内新鲜操作目录，操作定义不再进缓存）：</h3>
 * <table border="1">
 *   <tr><th>常量名</th><th>code</th><th>模式</th><th>TTL</th><th>说明</th></tr>
 *   <tr><td>EFFECTIVE_ROLES</td><td>perm:effective-roles</td><td>L2_ONLY</td><td>10s</td><td>快照链路</td></tr>
 *   <tr><td>ROLE_PERM_SNAPSHOT</td><td>perm:role-perm-snapshot</td><td>L2_ONLY</td><td>10s</td><td>快照链路</td></tr>
 *   <tr><td>TYPE_VALUE</td><td>perm:type-value</td><td>L2_ONLY</td><td>10s</td><td>快照链路</td></tr>
 *   <tr><td>TYPE_CODE</td><td>perm:type-code</td><td>L2_ONLY</td><td>10s</td><td>快照链路</td></tr>
 *   <tr><td>CONDITION_RULES</td><td>perm:condition-rules</td><td>L2_ONLY</td><td>10s</td><td>快照链路（内联进快照）</td></tr>
 *   <tr><td>ROLE_MUTEX_RULE</td><td>perm:role-mutex-rule</td><td>L2_ONLY</td><td>10s</td><td>快照链路</td></tr>
 *   <tr><td>ORG_VISIBILITY</td><td>access:org-visibility</td><td>L2_ONLY</td><td>60s</td><td>不影响接口快照；039 越域归位（原 admin:org-visibility）</td></tr>
 *   <tr><td>DICT_TYPES</td><td>admin:dict-types</td><td>L2_ONLY</td><td>60m</td><td>自 AdminCacheCatalog 迁入（039），code 不变；T-ACCESS-166 随 L1_L2 模式删除改 L2_ONLY，失效即全实例可见</td></tr>
 * </table>
 *
 * <h3>快照链路安全边界（T-ACCESS-008 用户决策 2026-08-21；T-ACCESS-060 按新准入依赖面重推导）：</h3>
 * <p>
 * 可能影响准入快照的 6 个事实族目录统一 L2_ONLY、TTL≤10s、不创建授权 L1
 * （操作定义/条件规则原文/路由映射/服务配置为快照构建期新鲜库读，不占预算——
 * T-ACCESS-057/059 实核）；最坏陈旧＝事实族 L2≤10s＋构建耗时≤5s（网关回源截止约束
 * ——generatedAt 在构建完成后计算，构建期事实年龄继续增长）＋快照有效期
 * {@code PermissionAdmissionAppService.SNAPSHOT_TTL} 15s（网关按服务端 expiresAt 门禁，
 * L1 TTL 15s 仅作丢失广播兜底）＝30s＝30s 目标压线达标（0 余量），超限由
 * {@code PermCacheBoundaryValidator}
 * 启动校验强制（方程锁：调大任一常量即启动失败；网关侧另锁 L1≤15s＋回源截止≤5s）。
 * 读路径 miss 回填必须使用 {@code CacheService.beginRead} 令牌写入剩余 TTL。
 * </p>
 */
public final class AccessCacheCatalog {

    private AccessCacheCatalog() {
    }

    /**
     * 用户有效角色缓存（快照链路）
     * <p>
     * Key: userId
     * Value: Set&lt;Long&gt; 角色ID集合
     * </p>
     */
    public static final CacheCatalogEntry<Set<Long>> EFFECTIVE_ROLES =
        CacheCatalogEntry.<Set<Long>>builder()
            .code("perm:effective-roles")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<Set<Long>>() {})
            .build();

    /**
     * 角色权限快照缓存（快照链路）
     * <p>
     * Key: roleId
     * Value: List&lt;RolePermEntry&gt; 角色的原始权限记录（条件评估前、互斥过滤前）。
     * 空权限角色缓存空列表（List.of()，非 null）防穿透。
     * T-PERM-018：GRANT_LIST 清单面读路径激活（QueryReadSupport getBatch 批量查
     * roleIds，miss 集合 1 SQL，putBatch 回填）。
     * </p>
     */
    public static final CacheCatalogEntry<List<cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry>> ROLE_PERM_SNAPSHOT =
        CacheCatalogEntry.<List<cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry>>builder()
            .code("perm:role-perm-snapshot")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<List<cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry>>() {})
            .build();

    /**
     * 类型值映射缓存（快照链路）
     * <p>
     * Key: typeKey + ":" + typeCode（经 BusinessKeyUtil.typeValueCacheKey 构造，格式 golden 锁定）
     * Value: Map&lt;String, Integer&gt; 类型码 -&gt; 类型值
     * </p>
     */
    public static final CacheCatalogEntry<Map<String, Integer>> TYPE_VALUE =
        CacheCatalogEntry.<Map<String, Integer>>builder()
            .code("perm:type-value")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<Map<String, Integer>>() {})
            .build();

    /**
     * 类型码缓存（快照链路）
     * <p>
     * Key: typeKey + ":" + typeValue（经 BusinessKeyUtil.typeCodeCacheKey 构造，格式 golden 锁定）
     * Value: String 类型码
     * </p>
     */
    public static final CacheCatalogEntry<String> TYPE_CODE =
        CacheCatalogEntry.<String>builder()
            .code("perm:type-code")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<String>() {})
            .build();

    /**
     * 条件规则缓存（快照链路——可下发条件内联进接口快照）
     * <p>
     * Key: conditionId
     * Value: JsonNode 规则 JSON
     * </p>
     */
    public static final CacheCatalogEntry<JsonNode> CONDITION_RULES =
        CacheCatalogEntry.<JsonNode>builder()
            .code("perm:condition-rules")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<JsonNode>() {})
            .build();

    /**
     * 角色互斥规则缓存（全部判定入口共同消费——resolveJudgementRoleIds 角色解析时叠加，T-PERM-075）
     * <p>
     * Key: "all"（单一键）
     * Value: String JSON数组格式的互斥规则
     * </p>
     */
    public static final CacheCatalogEntry<String> ROLE_MUTEX_RULE =
        CacheCatalogEntry.<String>builder()
            .code("perm:role-mutex-rule")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<String>() {})
            .build();

    /**
     * 操作者可见组织范围缓存
     * <p>
     * Key: operatorId（操作者用户 ID）
     * Value: Set&lt;Long&gt; 操作者通过 ORG:VIEW 可见的默认树组织 ID 集合
     * <p>
     * L2_ONLY（用户决策）：安全敏感目录，L1 本地缓存会造成跨实例旧可见范围；
     * 纯 Redis 共享存储 + 权限变更后租户级 evictAll 保证全实例一致。
     * 不影响接口权限快照——TTL 不受 10 秒边界约束，60 秒吸收高频查询。
     * code 于 T-ACCESS-039 越域归位：admin:org-visibility → access:org-visibility
     * （org 能力读写 + 权限变更触发失效的跨能力条目，取服务级前缀）。
     * </p>
     */
    public static final CacheCatalogEntry<Set<Long>> ORG_VISIBILITY =
        CacheCatalogEntry.<Set<Long>>builder()
            .code("access:org-visibility")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(60))
            .valueType(new TypeRef<Set<Long>>() {})
            .build();

    /**
     * 字典类型缓存（T-ACCESS-039 自 AdminCacheCatalog 迁入，code 不变）
     * <p>
     * Key: "all"（全局键）
     * Value: List&lt;DictTypeResp&gt; 字典数据列表
     * L2_ONLY（T-ACCESS-166）：原 L1_L2 复合模式随缓存瘦身删除；L2 为全实例共享存储，
     * 写后失效删除 L2 键即全实例可见，无需本地副本。
     * </p>
     */
    public static final CacheCatalogEntry<List<DictTypeResp>> DICT_TYPES =
        CacheCatalogEntry.<List<DictTypeResp>>builder()
            .code("admin:dict-types")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofMinutes(60))
            .valueType(new TypeRef<List<DictTypeResp>>() {})
            .build();
}
