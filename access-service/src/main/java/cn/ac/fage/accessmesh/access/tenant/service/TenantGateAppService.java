package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.common.security.TenantGateResolveResp;

/** 租户门禁回源（Gateway 经内部端点调用）。 */
public interface TenantGateAppService {
    TenantGateResolveResp resolve(long tenantId);
}
