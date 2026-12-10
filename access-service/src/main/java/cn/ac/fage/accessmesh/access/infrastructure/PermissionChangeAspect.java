package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.dev33.satoken.stp.StpUtil;
import cn.ac.fage.accessmesh.perm.common.event.PermInvalidateEvent;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.cache.PermInvalidationPublisher;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;

/**
 * 权限变更切面
 * <p>
 * 拦截标注 {@link PermissionChange} 的 AppService 写方法，统一处理缓存失效与广播：
 * <ol>
 *   <li>入口绑定 {@link PermissionChangeContext}（仅最外层成为 owner）</li>
 *   <li>业务方法体执行（体内通过 {@code mark*} 登记影响范围）</li>
 *   <li>owner 在事务提交后（afterCommit）flush：evict 相关缓存 + 广播 {@link PermInvalidateEvent}</li>
 *   <li>afterCompletion 清理 ThreadLocal（异常回滚同样清理）</li>
 * </ol>
 * </p>
 * <p>
 * <b>铁律 P1-B 达标</b>：afterCommit 注册由本切面（框架侧）统一完成，业务方法体内不再手写
 * {@code TransactionSynchronizationManager}。
 * </p>
 */
@Aspect
@Component
public class PermissionChangeAspect {

    private static final Logger log = LoggerFactory.getLogger(PermissionChangeAspect.class);

    /** ROLE_MUTEX_RULE 的租户级单键（整租户规则集一个条目）。 */
    private static final String ROLE_MUTEX_RULE_KEY = "all";

    private final SubjectDomainService subjectDomainService;
    private final CacheService cacheService;
    private final PermInvalidationPublisher publisher;
    private final RoleResourcePermissionDomainService roleResourcePermissionDomainService;

    public PermissionChangeAspect(SubjectDomainService subjectDomainService,
                                  CacheService cacheService,
                                  PermInvalidationPublisher publisher,
                                  RoleResourcePermissionDomainService roleResourcePermissionDomainService) {
        this.subjectDomainService = subjectDomainService;
        this.cacheService = cacheService;
        this.publisher = publisher;
        this.roleResourcePermissionDomainService = roleResourcePermissionDomainService;
    }

    @Around("@annotation(pc)")
    public Object around(ProceedingJoinPoint joinPoint, PermissionChange pc) throws Throwable {
        boolean owner = PermissionChangeContext.bindIfAbsent();
        try {
            Object result = joinPoint.proceed();
            if (owner) {
                PermissionChangeContext.Accumulator acc = PermissionChangeContext.snapshot();
                if (acc != null && !acc.isEmpty()) {
                    scheduleFlush(acc);
                } else {
                    // 成功但未登记变更（no-op 路径：空入参/已删/无受影响项）：
                    // 立即清理 ThreadLocal，避免残留到线程池后续请求导致 bindIfAbsent 误判非 owner、
                    // 真实变更 mark 落入旧 context 且无 owner flush/clear（失效与广播被跳过）。
                    PermissionChangeContext.clear();
                }
            }
            return result;
        } catch (Throwable t) {
            if (owner) {
                // 回滚或非事务异常：清理 ThreadLocal，不 flush（数据已回滚，无需失效）
                PermissionChangeContext.clear();
            }
            throw t;
        }
    }

    /**
     * 安排 flush：事务激活时注册 afterCommit + afterCompletion；无事务时立即 flush + clear。
     */
    private void scheduleFlush(PermissionChangeContext.Accumulator acc) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    PermissionChangeAspect.this.flush(acc);
                }

                @Override
                public void afterCompletion(int status) {
                    PermissionChangeContext.clear();
                }
            });
        } else {
            // 无事务上下文（不应发生在 @Transactional 写方法，但防御性处理）
            flush(acc);
            PermissionChangeContext.clear();
        }
    }

    /**
     * 执行缓存失效 + 广播。afterCommit 已是提交后，读已提交数据；evict 即时失效（非再注册 sync）。
     */
    private void flush(PermissionChangeContext.Accumulator acc) {
        Long tenantId = acc.tenantId();
        if (tenantId == null) {
            log.debug("PermissionChange flush skipped: tenantId not set in accumulator");
            return;
        }
        Set<Long> roleIds = acc.roleIds();
        Set<Long> userIds = acc.userIds();
        Set<Long> conditionIds = acc.conditionIds();
        Set<Long> roleSnapshotIds = acc.roleSnapshotIds();
        Set<String> serviceCodes = acc.serviceCodes();

        // 0. 原生会话吊销（T-ACCESS-170）：停用/删除用户的事务已提交，立即登出其全部会话。
        //    与下方缓存失效互不阻断：单个用户登出失败只告警，继续处理其余用户与失效
        for (Long loginId : acc.logoutUserIds()) {
            try {
                StpUtil.logout(loginId);
            } catch (Exception e) {
                log.error("Session logout failed after commit (tenantId={}, userId={}): {}",
                    tenantId, loginId, e.getMessage(), e);
            }
        }

        try {
            // 1. 角色维度失效（反查受影响用户，失效 EFFECTIVE_ROLES）—— T-PERM-018 P2 批量化，消除按角色循环 N+1
            if (!roleIds.isEmpty()) {
                subjectDomainService.invalidateRoleCacheByRoles(tenantId, roleIds);
            }
            // 角色权限变更（grant/revoke/资源删除）→ 失效 ROLE_PERM_SNAPSHOT（roleId 级精确）
            if (!roleIds.isEmpty()) {
                cacheService.evictBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, tenantId, roleIds);
            }
            // 2. 用户维度失效
            if (!userIds.isEmpty()) {
                subjectDomainService.invalidateRoleCacheBatch(tenantId, userIds);
            }
            // 3. 条件规则失效（即时 evictBatch，消除原 evictConditionCache 的双重注册）
            if (!conditionIds.isEmpty()) {
                cacheService.evictBatch(AccessCacheCatalog.CONDITION_RULES, tenantId, conditionIds);
            }
            // 4. 角色权限快照直清（角色删除场景）
            if (!roleSnapshotIds.isEmpty()) {
                cacheService.evictBatch(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, tenantId, roleSnapshotIds);
            }
            // 4.5 （用户决策：租户级失效）：任何权限/角色/成员变更后清除
            // 操作者可见组织范围缓存（ORG_VISIBILITY）——可见范围依赖全部权限，操作者集合不可枚举，
            // 租户级目录清除保证权限回收/组织树变更后旧范围不继续暴露。
            // 旧命名空间 evict-only 别名已删除（Q-006 过渡窗口关闭，T-ACCESS-054）
            cacheService.evictAll(AccessCacheCatalog.ORG_VISIBILITY, tenantId);
            // 4.6 markConditions 通道统一反查（T-ACCESS-060，N19）：公共条件的表达式/启停/删除改变
            // 准入候选的在线判定结论——按「引用条件的授权类型→该类型所需操作→映射服务」安全超集
            // 反查并并入 serviceCodes 广播（不沿旧授权资源=API 资源联接）。afterCommit 反查读已提交数据；反查失败仅损失
            // 条件服务并入（网关快照 TTL 兜底），不得阻断本 flush 其余失效与广播
            if (!conditionIds.isEmpty()) {
                try {
                    Set<String> conditionServices =
                        roleResourcePermissionDomainService.selectServiceCodesByConditionGrantTypes(tenantId, conditionIds);
                    if (!conditionServices.isEmpty()) {
                        serviceCodes = new java.util.HashSet<>(serviceCodes);
                        serviceCodes.addAll(conditionServices);
                    }
                } catch (Exception e) {
                    log.warn("Condition->service reverse lookup failed, skip merging condition services "
                        + "(tenantId={}, conditionIds={}): {}", tenantId, conditionIds, e.getMessage());
                }
            }
            // 4.7 互斥规则变更（T-ACCESS-175）：ROLE_MUTEX_RULE 是租户级单键（"all"），即时失效；
            //     受影响的用户/服务集合不可枚举，网关按租户级清理（见下方 tenantWide 广播）
            if (acc.conflictRulesChanged()) {
                cacheService.evict(AccessCacheCatalog.ROLE_MUTEX_RULE, tenantId, ROLE_MUTEX_RULE_KEY);
            }
            // 5. 广播失效事件（含 serviceCodes：API mapping/资源/sync 变更触发 Gateway 清本地快照，T-PERM-006 实现）
            if (acc.conflictRulesChanged()) {
                publisher.publish(tenantId, roleIds, userIds, serviceCodes, true);
            } else {
                publisher.publish(tenantId, roleIds, userIds, serviceCodes);
            }
        } catch (Exception e) {
            // flush 失败不抛异常（事务已提交）；靠 TTL 兜底最终一致
            log.error("PermissionChange flush failed (tenantId={}): {}", tenantId, e.getMessage(), e);
        }
    }
}
