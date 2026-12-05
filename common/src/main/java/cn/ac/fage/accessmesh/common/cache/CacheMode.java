package cn.ac.fage.accessmesh.common.cache;

/**
 * 缓存模式枚举
 * <p>
 * 定义两种缓存模式（L1_L2 复合模式与其 RTopic 跨实例 L1 失效广播已随 T-ACCESS-166 删除，
 * 全平台收敛为 access-service L2_ONLY + gateway L1_ONLY）：
 * <ul>
 *   <li>L2_ONLY: 仅 Redis 分布式缓存（使用 Redisson RBucket）</li>
 *   <li>L1_ONLY: 仅本地缓存（使用 Caffeine，无 Redis 依赖）</li>
 * </ul>
 * </p>
 */
public enum CacheMode {

    /**
     * 仅 L2 分布式缓存模式
     * <p>
     * 使用 Redisson RBucket 实现：
     * - 纯 Redis 存储，无本地缓存
     * - 适用于需要跨节点一致性的数据
     * </p>
     */
    L2_ONLY,

    /**
     * 仅 L1 本地缓存模式
     * <p>
     * 使用 Caffeine 实现：
     * - 纯本地缓存，无 Redis 依赖
     * - 适用于 Gateway 等无需分布式同步的场景
     * </p>
     */
    L1_ONLY
}
