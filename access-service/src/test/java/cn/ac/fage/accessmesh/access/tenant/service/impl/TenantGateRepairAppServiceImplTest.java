package cn.ac.fage.accessmesh.access.tenant.service.impl;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantGateState.Status;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 门禁修复只回写取得行锁的租户，且回写内容取自行锁内的最新数据库事实（T-ACCESS-167）。 */
class TenantGateRepairAppServiceImplTest {
    private final TenantDomainService tenants = mock(TenantDomainService.class);
    private final RedisTenantGateStore gates = mock(RedisTenantGateStore.class);
    private final TenantGateRepairAppServiceImpl service = new TenantGateRepairAppServiceImpl(tenants, gates);

    @Test
    @DisplayName("被其它变更占用的租户（未取得行锁）本轮跳过；取得锁的按数据库最新事实回写")
    void repairsOnlyLockedTenantsWithTheirLatestFacts() {
        when(tenants.lockBatch(List.of(1L, 2L, 3L))).thenReturn(List.of(1L, 3L));
        when(tenants.findBatch(List.of(1L, 3L))).thenReturn(List.of(row(1, 0, 2, 5), row(3, 1, 1, 7)));

        service.repair(List.of(1L, 2L, 3L));

        verify(gates).repair(1L, new TenantGateState(Status.DISABLED, 2, 5));
        verify(gates).repair(3L, new TenantGateState(Status.ENABLED, 1, 7));
        verify(gates, never()).repair(eq(2L), any());
    }

    @Test
    @DisplayName("没有取得任何行锁时不读数据库事实、不写 Redis")
    void skipsEverythingWhenNoRowIsLocked() {
        service.repair(List.of(1L, 2L));

        verifyNoInteractions(gates);
        verify(tenants, never()).findBatch(any());
    }

    private static SysTenant row(long id, int status, long epoch, long revision) {
        SysTenant row = new SysTenant();
        row.setId(id);
        row.setStatus(status);
        row.setSessionEpoch(epoch);
        row.setGateRevision(revision);
        return row;
    }
}
