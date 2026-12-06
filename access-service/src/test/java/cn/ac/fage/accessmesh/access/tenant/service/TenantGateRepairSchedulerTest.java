package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantGateState.Status;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 门禁巡检的处置范围（T-ACCESS-167，2026-12-06 用户确认「只修不一致」）：短过期时间下键缺失是常态，
 * 由读路径按需回源，巡检既不重建也不续期；只把「记录存在但落后于数据库」的租户交修复流程。
 */
class TenantGateRepairSchedulerTest {
    private static final int PAGE_SIZE = 200;

    private final TenantDomainService tenants = mock(TenantDomainService.class);
    private final RedisTenantGateStore gates = mock(RedisTenantGateStore.class);
    private final TenantGateRepairAppService repair = mock(TenantGateRepairAppService.class);
    private final TenantGateRepairScheduler scheduler = new TenantGateRepairScheduler(tenants, gates, repair);

    @Test
    @DisplayName("只修不一致：预阻断残留、无法识别、代次落后于数据库的记录送修；键缺失与一致的记录不动")
    void repairsOnlyRecordsThatAreBehindTheDatabase() {
        when(tenants.scan(0L, PAGE_SIZE)).thenReturn(List.of(
            row(1, 1, 4), row(2, 1, 4), row(3, 1, 4), row(4, 1, 4), row(5, 0, 4)));
        Map<Long, TenantGateState> records = new HashMap<>();
        records.put(1L, new TenantGateState(Status.BLOCKED, 1, 3));
        records.put(2L, new TenantGateState(Status.ENABLED, 1, 4));
        records.put(4L, new TenantGateState(Status.ENABLED, 1, 3));
        records.put(5L, TenantGateState.unavailable());
        when(gates.readAll(List.of(1L, 2L, 3L, 4L, 5L))).thenReturn(records);

        scheduler.repairNextPage();

        verify(repair).repair(List.of(1L, 4L, 5L));
    }

    @Test
    @DisplayName("记录全部一致或缺失（短过期时间下的常态）时不触发修复")
    void doesNotRepairWhenEveryRecordMatchesOrIsMissing() {
        when(tenants.scan(0L, PAGE_SIZE)).thenReturn(List.of(row(1, 1, 4), row(2, 0, 9)));
        when(gates.readAll(List.of(1L, 2L))).thenReturn(
            Map.of(1L, new TenantGateState(Status.ENABLED, 1, 4)));

        scheduler.repairNextPage();

        verifyNoInteractions(repair);
    }

    @Test
    @DisplayName("整页扫描后游标接续上一页末尾，页不满时回到起点")
    void cursorFollowsTheScannedPage() {
        List<SysTenant> fullPage = LongStream.rangeClosed(1, PAGE_SIZE)
            .mapToObj(id -> row(id, 1, 1)).toList();
        when(tenants.scan(0L, PAGE_SIZE)).thenReturn(fullPage);
        when(tenants.scan(PAGE_SIZE, PAGE_SIZE)).thenReturn(List.of(row(201, 1, 1)));
        when(gates.readAll(org.mockito.ArgumentMatchers.anyList())).thenReturn(Map.of());

        scheduler.repairNextPage();
        scheduler.repairNextPage();
        scheduler.repairNextPage();

        verify(tenants, org.mockito.Mockito.times(2)).scan(0L, PAGE_SIZE);
        verify(tenants).scan(PAGE_SIZE, PAGE_SIZE);
        verifyNoInteractions(repair);
    }

    @Test
    @DisplayName("空页回到游标起点且不读 Redis；Redis 读取失败只记日志，保留游标待下一轮")
    void toleratesEmptyPageAndRedisFailure() {
        when(tenants.scan(0L, PAGE_SIZE)).thenReturn(List.of());
        scheduler.repairNextPage();
        verifyNoInteractions(gates, repair);

        when(tenants.scan(0L, PAGE_SIZE)).thenReturn(List.of(row(1, 1, 4)));
        when(gates.readAll(List.of(1L))).thenThrow(new IllegalStateException("redis unreachable"));
        scheduler.repairNextPage();
        scheduler.repairNextPage();
        verifyNoInteractions(repair);
    }

    private static SysTenant row(long id, int status, long revision) {
        SysTenant row = new SysTenant();
        row.setId(id);
        row.setStatus(status);
        row.setSessionEpoch(1L);
        row.setGateRevision(revision);
        return row;
    }
}
