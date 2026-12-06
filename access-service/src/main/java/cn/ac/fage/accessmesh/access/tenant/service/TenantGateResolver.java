package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 门禁回源：读路径遇到键缺失、格式非法或预阻断记录时，从数据库取最新已提交事实并回填 Redis。
 * <p>
 * 回源不持租户行锁。回填走 {@link RedisTenantGateStore#publish} 的严格代次条件：进行中的状态变更
 * 写下的预阻断记录、比本次事实更新的终态都不会被覆盖；回填被拒只影响 Redis 记录，不影响返回的事实。
 * 同一租户的并发回源在进程内合并为一次数据库查询与回填，完成后立即移除，不缓存结果。
 * </p>
 */
@Component
public class TenantGateResolver {
    private final TenantDomainService tenants;
    private final RedisTenantGateStore gates;
    private final ConcurrentHashMap<Long, CompletableFuture<TenantGateState>> inFlight = new ConcurrentHashMap<>();

    public TenantGateResolver(TenantDomainService tenants, RedisTenantGateStore gates) {
        this.tenants = tenants;
        this.gates = gates;
    }

    /** 租户不存在或已删除时返回 UNAVAILABLE，调用方按门禁不可用拒绝；数据库或 Redis 故障同样按门禁未就绪抛出。 */
    public TenantGateState resolve(long tenantId) {
        CompletableFuture<TenantGateState> created = new CompletableFuture<>();
        CompletableFuture<TenantGateState> existing = inFlight.putIfAbsent(tenantId, created);
        if (existing != null) {
            return await(existing);
        }
        try {
            TenantGateState result = resolveOnce(tenantId);
            created.complete(result);
            return result;
        } catch (RuntimeException exception) {
            created.completeExceptionally(exception);
            throw exception;
        } catch (Error error) {
            created.completeExceptionally(error);
            throw error;
        } finally {
            inFlight.remove(tenantId, created);
        }
    }

    private TenantGateState resolveOnce(long tenantId) {
        try {
            SysTenant row = tenants.findGateFact(tenantId);
            if (row == null) return TenantGateState.unavailable();
            TenantGateState fact = TenantGateFacts.of(row);
            gates.publish(tenantId, fact);
            return fact;
        } catch (RuntimeException exception) {
            throw new TenantGateUnavailableException(exception);
        }
    }

    private static TenantGateState await(CompletableFuture<TenantGateState> future) {
        try {
            return future.join();
        } catch (CompletionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof TenantGateUnavailableException unavailable) throw unavailable;
            if (cause instanceof Error error) throw error;
            throw new TenantGateUnavailableException(cause != null ? cause : exception);
        }
    }
}
