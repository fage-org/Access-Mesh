package cn.ac.fage.accessmesh.access.tenant.service.impl;

import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateAppService;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateResolver;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveResp;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import org.springframework.stereotype.Service;

@Service
public class TenantGateAppServiceImpl implements TenantGateAppService {
    private final TenantGateResolver resolver;

    public TenantGateAppServiceImpl(TenantGateResolver resolver) {
        this.resolver = resolver;
    }

    /** 返回数据库已提交的门禁事实并回填 Redis；租户不存在按不存在处理，调用方（Gateway）一律拒绝放行。 */
    @Override
    public TenantGateResolveResp resolve(long tenantId) {
        TenantGateState state = resolver.resolve(tenantId);
        if (state.status() == TenantGateState.Status.UNAVAILABLE) {
            throw new BizException(AccessErrorCode.TENANT_NOT_FOUND.getCode(), AccessErrorCode.TENANT_NOT_FOUND.getMessage());
        }
        return new TenantGateResolveResp(tenantId, state.status().name(), state.sessionEpoch(), state.gateRevision());
    }
}
