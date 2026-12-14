package cn.ac.fage.accessmesh.perm.common.event;

import java.io.Serializable;
import java.util.Set;

/**
 * 权限失效广播事件
 * <p>
 * access-service 写路径事务提交后通过 Redis pub/sub（topic: {@code perm:invalidate}）广播。
 * Gateway 订阅后据此 evict 本地准入两层缓存（服务路由表与用户准入候选，T-ACCESS-181）。
 * </p>
 * <p>
 * 设计（v3.5 §7.2 缓存一致性总线）：失败兜底——广播丢失不影响事务，TTL（30-60s）自然过期最终一致。
 * </p>
 *
 * @param tenantId     租户ID（IR-1.4 多租户硬隔离，广播按租户分区）
 * @param roleIds      受影响角色ID集合（角色权限变更）
 * @param userIds      受影响用户ID集合（用户角色关系变更）
 * @param serviceCodes 受影响服务编码集合（API mapping / 资源 / syncInterfaces 变更 → Gateway 本地快照陈旧）
 * @param tenantWide   受影响面不可枚举（如互斥规则变更，T-ACCESS-175）：Gateway 无条件做租户级清理
 */
public record PermInvalidateEvent(Long tenantId, Set<Long> roleIds, Set<Long> userIds, Set<String> serviceCodes,
                                 boolean tenantWide) implements Serializable {

    /** 常规形态：清理范围由 roleIds/userIds/serviceCodes 三者决定。 */
    public PermInvalidateEvent(Long tenantId, Set<Long> roleIds, Set<Long> userIds, Set<String> serviceCodes) {
        this(tenantId, roleIds, userIds, serviceCodes, false);
    }
}
