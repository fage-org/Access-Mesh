package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.common.security.TenantGateState;

import java.util.Objects;

/** sys_tenant 行与门禁状态之间的转换；数据库是事实源，Redis 记录只是带过期时间的副本。 */
public final class TenantGateFacts {
    private TenantGateFacts() {}

    /** 行内已提交的门禁事实（status=1 为启用，其余取值一律按停用处理）。 */
    public static TenantGateState of(SysTenant row) {
        return new TenantGateState(
            Integer.valueOf(1).equals(row.getStatus())
                ? TenantGateState.Status.ENABLED : TenantGateState.Status.DISABLED,
            Objects.requireNonNull(row.getSessionEpoch(), "sessionEpoch"),
            Objects.requireNonNull(row.getGateRevision(), "gateRevision"));
    }

    /** 记录存在但落后于数据库事实：预阻断残留、无法识别的记录（格式非法或类型不符），或代次更小的旧终态。键缺失（null）不算落后。 */
    public static boolean behind(SysTenant row, TenantGateState state) {
        return state != null && (state.status() == TenantGateState.Status.BLOCKED
            || state.status() == TenantGateState.Status.UNAVAILABLE
            || state.gateRevision() < row.getGateRevision());
    }
}
