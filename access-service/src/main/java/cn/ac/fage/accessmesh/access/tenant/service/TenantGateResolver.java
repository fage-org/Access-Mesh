package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import org.springframework.stereotype.Component;

/**
 * 门禁回源：读路径遇到键缺失、格式非法或预阻断记录时，从数据库取最新已提交事实并回填 Redis。
 * <p>
 * 回源不持租户行锁。回填走 {@link RedisTenantGateStore#publish} 的严格代次条件：进行中的状态变更
 * 写下的预阻断记录、比本次事实更新的终态都不会被覆盖；回填被拒只影响 Redis 记录，不影响返回的事实。
 * </p>
 */
@Component
public class TenantGateResolver {
    private final TenantDomainService tenants;
    private final RedisTenantGateStore gates;

    public TenantGateResolver(TenantDomainService tenants, RedisTenantGateStore gates) {
        this.tenants = tenants;
        this.gates = gates;
    }

    /** 租户不存在或已删除时返回 UNAVAILABLE，调用方按门禁不可用拒绝；数据库或 Redis 故障同样按门禁未就绪抛出。 */
    public TenantGateState resolve(long tenantId) {
        try {
            SysTenant row = tenants.findGateFact(tenantId);
            if (row == null) return TenantGateState.unavailable();
            TenantGateState fact = TenantGateFacts.of(row);
            gates.publish(tenantId, fact);
            return fact;
        } catch (RuntimeException exception) {
            throw new TenantGateUnavailableException(exception);
        }
    }
}
