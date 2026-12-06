package cn.ac.fage.accessmesh.access.tenant.dto;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import java.time.LocalDateTime;

public record TenantResp(Long id, String code, String name, Integer status, Long adminUserId,
                         String accessState, LocalDateTime createdAt, LocalDateTime updatedAt) {
    /**
     * 访问状态：运行时记录与数据库事实一致取记录状态；键缺失或格式非法取数据库状态（读路径会按需回源）；
     * Redis 不可读（gate 为 null）、预阻断中或记录落后于数据库时为 UNAVAILABLE。
     */
    public static TenantResp from(SysTenant row, TenantGateState gate) {
        TenantGateState fact = new TenantGateState(
            Integer.valueOf(1).equals(row.getStatus()) ? TenantGateState.Status.ENABLED
                : TenantGateState.Status.DISABLED,
            row.getSessionEpoch(), row.getGateRevision());
        String accessState;
        if (gate == null || gate.status() == TenantGateState.Status.BLOCKED) accessState = "UNAVAILABLE";
        else if (gate.status() == TenantGateState.Status.UNAVAILABLE) accessState = fact.status().name();
        else accessState = gate.equals(fact) ? gate.status().name() : "UNAVAILABLE";
        return new TenantResp(row.getId(), row.getCode(), row.getName(), row.getStatus(), row.getAdminUserId(),
            accessState, row.getCreatedAt(), row.getUpdatedAt());
    }
}
