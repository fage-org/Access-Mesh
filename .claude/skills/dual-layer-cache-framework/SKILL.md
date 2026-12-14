---
name: dual-layer-cache-framework
description: >-
  AccessMesh 统一缓存框架规范。
  TRIGGER when: 涉及缓存相关代码、`CacheService`、`CacheCatalogEntry`、`CacheMode`、
  `RedissonBucketStore`、`CaffeineLocalCacheStore`、
  `CacheAutoConfiguration`、`RedissonCacheAutoConfiguration`、`CacheReadToken`、
  缓存失效逻辑、关键词 "cache"、"缓存"、
  "Redis"、"Redisson"、"Caffeine"、"evictAfterCommit"、"getBatch"、`CacheProperties`、
  "剩余 TTL"、"beginRead"、"单次有效 TTL"。
origin: project
metadata:
  project: AccessMesh
  version: "3.5.0"
---

# 统一缓存框架规范

涉及 Redis/Redisson **事务互斥锁**时，先读[工程规范 §9.4](../../../docs/design/project-rules.md#backend-concurrency)与[公共锁规范](../../../docs/design/redis-transaction-locks.md)。本技能的缓存故障回源规则不适用于取锁失败，不能据此继续无锁写入；锁规范由该入口统一维护。

本技能描述 AccessMesh 当前生效的统一缓存方案。缓存基础设施已经从旧的 `GenericCacheManager` / `AbstractGenericCacheManager` 模型收敛为 `CacheService + CacheCatalogEntry + Store SPI`（T-ACCESS-008 起 TTL 全面 `java.time.Duration` 秒级精度，并有剩余 TTL 回填）。T-ACCESS-166 起删除 `L1_L2` 复合模式与 RTopic 跨实例 L1 失效广播：全平台只有 `access-service(L2_ONLY)` + `gateway(L1_ONLY)` 两种形态。

## 框架位置

`common/src/main/java/cn/ac/fage/accessmesh/common/cache/`

**核心组件**:

- `CacheService` - 业务侧唯一缓存入口
- `DefaultCacheService` - 默认实现，按 `CacheMode` 路由到可用 store
- `CacheCatalogEntry<V>` - 类型化缓存描述符（TTL 为 `Duration`，秒级精度；`mode` 必填）
- `CacheReadToken<V>` - 授权 L2 miss 剩余 TTL 回填令牌（`beginRead` 产生）
- `CacheMode` - `L2_ONLY` / `L1_ONLY`
- `CacheKeyUtil` - 统一 key 生成工具
- `CacheProperties` - 代码默认值 + YAML 运维覆盖（Spring Duration 文法 `15s`/`5m`）
- `CacheAutoConfiguration` - 装配唯一 `CacheService`（`accessmesh.cache.enabled`，默认启用，显式 false 关闭）
- `RedissonCacheAutoConfiguration` - 仅在 Redisson 可用时补充 L2 store bean

## 当前装配模型

### 1. 只有一个 CacheService bean

- `CacheAutoConfiguration` 装配唯一的 `CacheService`（`accessmesh.cache.enabled`，默认启用，显式 false 关闭）
- `RedissonCacheAutoConfiguration` 不再创建第二个 `CacheService`
- Redisson 自动配置只负责贡献：
  - `RedissonBucketStore`
- 无 Redisson 依赖时：`CacheService` 仅支持 `L1_ONLY`（Gateway 形态，保留 `gw:` 前缀）
- 有 Redisson 依赖时：同一个 `CacheService` 自动接入 `L2_ONLY`

### 2. 两种缓存模式

| 模式      | 实现                      | 用途                                            |
| --------- | ------------------------- | ----------------------------------------------- |
| `L2_ONLY` | `RedissonBucketStore`     | 纯分布式缓存；access-service 全册目录一律此模式（授权快照链路 6 目录 TTL≤10s，由启动校验强制） |
| `L1_ONLY` | `CaffeineLocalCacheStore` | 纯本地缓存，例如 gateway 快照（TTL≤15s）       |

`CacheCatalogEntry.mode` 没有默认值：本地缓存与分布式缓存的一致性语义不同，目录定义漏写 mode 在构建期失败。

## 键格式

```text
{tenantId}:{catalogCode}:{identifier}
```

示例：

- `1:perm:effective-roles:456`
- `1:perm:role-perm-snapshot:1001`
- `1:access:org-visibility:789`（T-ACCESS-039 越域归位条目）

要求：

- `catalogCode` 必须带服务前缀，如 `perm:*`、`admin:*`、`gw:*`（access-service 内按 `admin:/perm:/access:` 前缀，Gateway 独立部署保留 `gw:` 前缀）
- 全部小写，使用 `:` 分隔
- 禁止直接拼接未经规整的原始用户输入

## 业务使用模式

业务侧统一采用显式 Cache Aside 四步模式，**不提供 loader 回调**：

```java
Set<Long> roles = cacheService.get(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userId);
if (roles == null) {
    roles = userRoleMapper.selectRoleIds(tenantId, userId);
    if (roles != null) {
        cacheService.put(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userId, roles);
    }
}
return roles;
```

> 上面第一段只说明框架调用形态。查询侧目录（`EFFECTIVE_ROLES` 等快照链路条目）的读写入口在领域服务，业务代码不直接读写；其中查询侧读取入口自 T-ACCESS-173 起只允许权限引擎共享内核 `engine.kernel` 调用（架构测试 `QueryBoundaryArchitectureTest` 缓存入口锁），见[查询技能](../permission-query-pipeline/SKILL.md)。

写路径统一在事务提交后失效：

```java
cacheService.evictAfterCommit(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userId);
cacheService.evictBatchAfterCommit(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userIds);
```

订阅重连等不依赖租户枚举的恢复场景可使用 catalog 级跨租户全清（L2 走 SCAN，禁止高频调用）。Gateway 准入快照是路由表与候选两层、各一个目录，全清必须两层一起清（`InterfaceSnapshotCacheInvalidator.clearAll` 即此形态）：

```java
cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES);
cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES);
```

## 授权读取剩余 TTL 回填（T-ACCESS-008，强制）

授权 L2 目录 miss 后，**在开始数据库读取事务或快照查询之前**调用 `beginRead` 记录单调时钟起点，回填只写「读取起点 + catalog TTL」扣除耗时后的剩余 TTL：

```java
Map<Long, Set<Long>> cached = cacheService.getBatch(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userIds);
// ... 计算 miss 集合 ...
if (!miss.isEmpty()) {
    CacheReadToken<Set<Long>> token = cacheService.beginRead(AccessCacheCatalog.EFFECTIVE_ROLES); // DB 读取前
    Map<Long, Set<Long>> loaded = loadFromDb(miss);                                            // 1 SQL
    cacheService.putBatch(token, tenantId, loaded);                                            // 只写剩余 TTL
}
```

- 剩余 ≤0 时框架不写入（预算耗尽）
- 单条、批量、并发合并和重试**不得重新调用 beginRead 重置起点**（批量共享一个令牌）
- 需要显式单次有效 TTL 时可用裸重载 `put(catalog, tenantId, id, value, Duration)` / `putBatch(..., Duration)`，框架强制不超过 catalog 有效 TTL、≤0 不写

## 授权缓存安全边界（30 秒，启动强制）

- access-service 快照链路 6 目录（`perm:effective-roles`、`perm:role-perm-snapshot`、`perm:type-value`、`perm:type-code`、`perm:condition-rules`、`perm:role-mutex-rule`）必须 **L2_ONLY 且有效 L2 TTL≤10s**（含 YAML 覆盖值）——`PermCacheBoundaryValidator` 启动校验，超限启动失败
- Gateway 两层准入快照目录（`gw:interface-admission-routes`、`gw:interface-admission-candidates`）各自有效 L1 TTL≤15s（含 YAML 覆盖值）、快照加载全链路截止≤5s（`gateway.permission.snapshot-load-deadline`）——`GatewayCacheBoundaryValidator` 逐目录启动校验
- 预算 10s + 5s + 15s ≤ 30s 为最坏陈旧窗口；超截止的快照不写缓存并 fail-closed 503
- 权限缓存不可用时绕过缓存查数据库；无法得到可信授权结果 fail-closed

## 缓存模式收敛（T-ACCESS-166）

- access-service 全册目录一律 `L2_ONLY`：`evict` / `evictBatch` / `evictAll` 删除的是全实例共享的 L2 键，失效对所有实例即时可见，不需要本地副本，也没有跨实例 L1 失效广播。`AccessCacheCatalogBoundaryTest` 以反射精确集锁定该收敛（新增目录带回本地副本即红）。
- gateway 的 `L1_ONLY` 快照由既有的权限变更发布/订阅通道（`PermInvalidationPublisher` / `PermInvalidationSubscriber`）清理，该通道不是缓存框架的一部分，不随缓存目录增删。准入快照按两层协同失效（经 `InterfaceSnapshotCacheInvalidator`）：只带 `userIds` 的广播只清候选层，带 `serviceCodes` 的广播清该服务的路由表并联动清该服务下全部用户的候选。
- 不预先引入 L2 TTL 抖动与进程内 single-flight；需要跨节点一致的新目录直接用 `L2_ONLY`，性能数据证明必须启用授权 L1 时才评估租户级权限版本屏障。

## Catalog 设计规范

每个模块维护自己的 catalog 常量类，不在业务代码里传字符串：

```java
public final class AccessCacheCatalog {
    // 快照链路目录：L2_ONLY ≤10s（不创建授权 L1）
    public static final CacheCatalogEntry<Set<Long>> EFFECTIVE_ROLES =
        CacheCatalogEntry.<Set<Long>>builder()
            .code("perm:effective-roles")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<Set<Long>>() {})
            .build();

    // 非快照链路目录同样 L2_ONLY（安全敏感，不建本地副本；TTL 不受 10 秒边界约束）
    public static final CacheCatalogEntry<Set<Long>> ORG_VISIBILITY =
        CacheCatalogEntry.<Set<Long>>builder()
            .code("access:org-visibility")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(60))
            .valueType(new TypeRef<Set<Long>>() {})
            .build();
}
```

要求：

- `CacheCatalogEntry` 是业务缓存的唯一描述方式
- `mode` 必填（`L2_ONLY` 或 `L1_ONLY`）；`l1Ttl`/`l1MaxSize` 只对 `L1_ONLY` 有意义，`l2Ttl` 只对 `L2_ONLY` 有意义
- 默认 TTL 和容量优先写在 catalog 常量中（`Duration` 秒级精度；分钟字段 `l1TtlMinutes`/`l2TtlMinutes` 及 YAML `l1-expire-minutes`/`l2-ttl-minutes` 已删除，无兼容别名）
- 运维需要覆盖时再用 `accessmesh.cache.default-config.*` 和 `accessmesh.cache.catalogs.*`（如 `accessmesh.cache.catalogs."[perm:effective-roles]".l2-ttl: 10s`）
- **覆盖键按 catalog code 精确匹配，未知 code 的覆盖静默不生效**——`PermCacheBoundaryValidator` 启动期对未知 code 覆盖键打 WARN（Q-006，T-ACCESS-048）；catalog code 改名后旧 Nacos 覆盖键即属此类
- **evict-only 别名条目**（Q-006，T-ACCESS-048）：catalog code 改名后滚动发布期新旧实例并存，旧命名空间 `{tenantId}:<旧code>:*` 键按前缀扫描互不可删——改名条目须配一个同 valueType/同 mode 的旧 code 别名（先例 `ORG_VISIBILITY_LEGACY`），写路径失效同批两次 `evictAll`（新 code + 别名）；别名**禁止用于 get/put**，过渡窗口结束后整体删除；TTL 覆盖键的未知 code 检测须把别名排除在已知集合外（别名无读取路径，旧 code 残留覆盖恰是要告警对象）。唯一实例已随过渡窗口关闭删除（T-ACCESS-054，2026-09-24：别名条目+第二次 evictAll+三处回归锁同批退役，用户确认无旧构建实例在跑）——机制保留供未来改名复用，册内现有零别名（AccessCacheCatalogBoundaryTest 反射精确集双向锁）
- 业务侧禁止硬编码 TTL 换算

## 事务与失效规范

- 查询 miss 后可调用 `put` / `putBatch`（授权目录必须走 `beginRead` 令牌形态）
- 数据变更路径统一调用 `evictAfterCommit` / `evictBatchAfterCommit`
- 业务侧禁止手写 `TransactionSynchronizationManager.registerSynchronization(...)`
- 业务侧不需要感知 store 内部细节

## 监控指标

框架自动埋点（Micrometer，tag `catalog`）：

- 命中区分：`cache.l1.hits` / `cache.l1.misses`（`L1_ONLY`）/ `cache.l2.hits` / `cache.l2.misses`（`L2_ONLY`）
- 回源回填：`cache.puts`（tag `layer=l1|l2`）
- 失效失败：`cache.invalidate.failures`（tag `type=evict`；evict/evictBatch/evictAll 及 catalog 级全清失败均计入）
- 故障：`cache.l2.errors`；Gateway fail-closed：`gateway.perm.fallback{mode=closed,...}`

## 禁止事项

- ❌ 禁止继续使用 `GenericCacheManager` / `AbstractGenericCacheManager`
- ❌ 禁止创建单缓存 `CacheManager`、region 类或 loader 回调适配层
- ❌ 禁止业务缓存直接操作 `RedisTemplate` / `StringRedisTemplate` / 裸 `Caffeine`
- ❌ 禁止业务缓存继续使用 `@Cacheable` / `@CacheEvict`
- ❌ 禁止在循环中逐个发起缓存 miss 加载或逐个 DB 查询，优先批量 `getBatch` / `putBatch`
- ❌ 禁止使用 Redis `KEYS` 命令，批量删除必须走 SCAN/分批删除
- ❌ 禁止在写事务中直接手工失效业务缓存，应优先使用 `evictAfterCommit`
- ❌ 禁止分钟制 TTL 字段或业务侧硬编码 TTL 换算（统一 `Duration` + catalog + `accessmesh.cache`）
- ❌ 禁止授权（快照链路）目录创建 L1 或配置有效 L2 TTL>10s（启动校验强制）
- ❌ 禁止在 access-service 目录使用 `L1_ONLY`、重建复合存储或跨实例 L1 失效广播（跨实例一致只靠共享 L2）

## 设计取舍

### 为什么保留 fallback CacheService

- gateway 等模块可能不依赖 Redisson
- 这类模块仍需复用统一的 `CacheService` 与 key/catalog 规范
- 因此 fallback 路径只负责 `L1_ONLY`
- 但 fallback 不能再与 Redisson 路径创建第二个 `CacheService` 竞争

### 为什么删除 L1_L2 复合模式与跨实例 L1 广播（T-ACCESS-166）

- 授权安全边界早已要求快照链路目录 L2_ONLY、不建本地 L1；删除前 access-service 仅剩 `DICT_TYPES` 一个 L1_L2 目录（字典服务在用）；该目录随本次迁移为 L2_ONLY 后，复合存储与 RTopic 广播器不再有任何消费者，只剩维护成本（该目录随后已随 T-ACCESS-165 字典能力移除而删除）
- 本地副本的生命周期短于、长于或等于 L2 都需要额外协调（TTL 门控、回填门控、广播丢失兜底），而没有广播时任何本地副本都会造成跨实例旧数据——access-service 目录不设本地副本是更简单且更强的约束
- `L2_ONLY` 保持简洁实现：不预先引入 TTL 抖动与进程内 single-flight，出现真实需求时再立项

## 验证清单

修改缓存相关代码后，至少检查：

1. 是否仍然只注入 `CacheService`，而不是私有 manager
2. 是否使用模块内的 `CacheCatalogEntry` 常量，而不是硬编码 key
3. 写路径是否改为 `evictAfterCommit` / `evictBatchAfterCommit`
4. gateway 无 Redisson 依赖时，是否仍只使用 `L1_ONLY`
5. access-service 有 Redisson 时，是否能拿到 `RedissonBucketStore`，且目录全部 `L2_ONLY`（无本地副本）
6. 授权（快照链路）目录回填是否走 `beginRead` 令牌 + 剩余 TTL（不重置起点）
7. 新增快照链路目录是否 L2_ONLY ≤10s 并纳入边界启动校验

## 相关文件

| 文件                                               | 说明                    |
| -------------------------------------------------- | ----------------------- |
| `common/cache/CacheService.java`                   | 统一缓存接口            |
| `common/cache/DefaultCacheService.java`            | 唯一服务实现            |
| `common/cache/CacheCatalogEntry.java`              | 类型化缓存描述符        |
| `common/cache/CacheReadToken.java`                 | 剩余 TTL 读取令牌       |
| `common/cache/CacheAutoConfiguration.java`         | 基础自动配置            |
| `common/cache/RedissonCacheAutoConfiguration.java` | Redisson store 自动配置 |
| `common/cache/impl/RedissonBucketStore.java`       | L2_ONLY 实现            |
| `common/cache/impl/CaffeineLocalCacheStore.java`   | L1_ONLY 实现            |
