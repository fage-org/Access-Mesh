package cn.ac.fage.accessmesh.common.security;

/**
 * Gateway 门禁回源响应：access-service 从数据库读到的租户门禁已提交事实。
 *
 * @param status        ENABLED / DISABLED
 * @param sessionEpoch  租户会话代次
 * @param gateRevision  门禁代次
 */
public record TenantGateResolveResp(long tenantId, String status, long sessionEpoch, long gateRevision) {
    public TenantGateState state() {
        return TenantGateState.fromWire(status + "|" + sessionEpoch + "|" + gateRevision);
    }
}
