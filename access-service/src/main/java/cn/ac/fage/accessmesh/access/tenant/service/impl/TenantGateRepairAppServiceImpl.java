package cn.ac.fage.accessmesh.access.tenant.service.impl;

import cn.ac.fage.accessmesh.access.tenant.service.TenantGateFacts;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateRepairAppService;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class TenantGateRepairAppServiceImpl implements TenantGateRepairAppService {
    private final TenantDomainService tenants;
    private final RedisTenantGateStore gates;

    public TenantGateRepairAppServiceImpl(TenantDomainService tenants, RedisTenantGateStore gates) {
        this.tenants = tenants;
        this.gates = gates;
    }

    /**
     * 批量取行锁（SKIP LOCKED：进行中的状态变更不被打断）后重读数据库最新事实，再逐租户单键条件回写。
     * 回写不延长未经核实的记录：现存记录不落后于数据库事实时保持不动。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void repair(List<Long> tenantIds) {
        List<Long> locked = tenants.lockBatch(tenantIds);
        if (locked.isEmpty()) return;
        for (var row : tenants.findBatch(locked)) {
            gates.repair(row.getId(), TenantGateFacts.of(row));
        }
    }
}
