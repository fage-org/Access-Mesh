package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantGateState.Status;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 门禁回源只返回数据库已提交事实；租户已删除、数据库或 Redis 故障一律按门禁未就绪抛出（T-ACCESS-167）。 */
class TenantGateResolverTest {
    private final TenantDomainService tenants = mock(TenantDomainService.class);
    private final RedisTenantGateStore gates = mock(RedisTenantGateStore.class);
    private final TenantGateResolver resolver = new TenantGateResolver(tenants, gates);

    @Test
    @DisplayName("读到已提交事实：原样返回并按代次条件回填 Redis（回填被拒不影响返回）")
    void returnsCommittedFactAndBackfillsRedis() {
        when(tenants.findGateFact(4L)).thenReturn(row(0, 8, 6));
        when(gates.publish(anyLong(), any())).thenReturn(false);

        assertThat(resolver.resolve(4L)).isEqualTo(new TenantGateState(Status.DISABLED, 8, 6));
        verify(gates).publish(4L, new TenantGateState(Status.DISABLED, 8, 6));
    }

    @Test
    @DisplayName("租户不存在或已删除：返回 UNAVAILABLE，不写 Redis")
    void returnsUnavailableForMissingTenant() {
        assertThat(resolver.resolve(4L)).isEqualTo(TenantGateState.unavailable());
        verifyNoInteractions(gates);
    }

    @Test
    @DisplayName("数据库不可读：按门禁未就绪抛出，不写 Redis（回源端点与读路径同口径）")
    void propagatesDatabaseFailureAsGateUnavailable() {
        when(tenants.findGateFact(4L)).thenThrow(new IllegalStateException("database unreachable"));

        assertThatThrownBy(() -> resolver.resolve(4L)).isInstanceOf(TenantGateUnavailableException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
        verifyNoInteractions(gates);
    }

    @Test
    @DisplayName("Redis 回填失败：数据库事实已读到仍按门禁未就绪抛出")
    void propagatesBackfillFailureAsGateUnavailable() {
        when(tenants.findGateFact(4L)).thenReturn(row(1, 1, 1));
        when(gates.publish(anyLong(), any())).thenThrow(new IllegalStateException("redis unreachable"));

        assertThatThrownBy(() -> resolver.resolve(4L)).isInstanceOf(TenantGateUnavailableException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
    }

    private static SysTenant row(int status, long epoch, long revision) {
        SysTenant row = new SysTenant();
        row.setId(4L);
        row.setStatus(status);
        row.setSessionEpoch(epoch);
        row.setGateRevision(revision);
        return row;
    }
}
