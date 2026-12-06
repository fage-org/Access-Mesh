package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 有界分页巡检：把「记录存在但落后于数据库」的门禁记录找出来交修复流程核对回写。
 * <p>
 * 键缺失是短过期时间下的常态，由读路径按需回源，巡检不重建也不续期——否则没有流量的租户
 * 每轮都会被重写。巡检与状态变更共用租户行锁（修复流程内 SKIP LOCKED）。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "access.tenant.gate-repair", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TenantGateRepairScheduler {
    private static final Logger log = LoggerFactory.getLogger(TenantGateRepairScheduler.class);
    private static final int PAGE_SIZE = 200;
    private final TenantDomainService tenants;
    private final RedisTenantGateStore gates;
    private final TenantGateRepairAppService repair;
    private long cursor;

    public TenantGateRepairScheduler(TenantDomainService tenants, RedisTenantGateStore gates,
                                     TenantGateRepairAppService repair) {
        this.tenants = tenants;
        this.gates = gates;
        this.repair = repair;
    }

    @Scheduled(fixedDelayString = "${access.tenant.gate-repair.delay:1000}")
    public void repairNextPage() {
        try {
            var rows = tenants.scan(cursor, PAGE_SIZE);
            if (rows.isEmpty()) {
                cursor = 0;
                return;
            }
            Map<Long, TenantGateState> states = gates.readAll(rows.stream().map(SysTenant::getId).toList());
            var pending = rows.stream()
                .filter(row -> TenantGateFacts.behind(row, states.get(row.getId())))
                .map(SysTenant::getId)
                .toList();
            if (!pending.isEmpty()) repair.repair(pending);
            cursor = rows.size() < PAGE_SIZE ? 0 : rows.getLast().getId();
        } catch (RuntimeException exception) {
            // 保留游标，下一次继续；落后记录至多存活一个门禁 TTL，期间读路径按需回源。整段堆栈入日志供排障。
            log.warn("Tenant gate repair unavailable", exception);
        }
    }
}
