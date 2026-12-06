package cn.ac.fage.accessmesh.common.security;

import jakarta.validation.constraints.Positive;

/** Gateway 门禁回源请求（内部服务认证，见 {@link TenantGateProtocol#RESOLVE_PATH}）。 */
public record TenantGateResolveReq(@Positive long tenantId) {}
