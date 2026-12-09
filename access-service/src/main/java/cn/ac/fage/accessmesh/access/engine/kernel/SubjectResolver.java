package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.SubjectResolution;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService.RoleMutexComputation;
import java.util.Objects;
import java.util.Set;

/**
 * 共享内核组件①：主体解析 + 角色互斥过滤。
 * <p>
 * 查询侧消费 {@code EFFECTIVE_ROLES} 与 {@code ROLE_MUTEX_RULE} 两个缓存的唯一入口：
 * {@link User} 主体经「有效角色（{@code EFFECTIVE_ROLES}，过滤前集合）叠加角色互斥双删
 * （{@code ROLE_MUTEX_RULE}）」解析；{@link Roles} 是可信内部指定的角色视角，原样采用，
 * 不解析用户、不做角色互斥过滤。被互斥剔除的角色对记入本次执行的证据，由根级统一输出日志
 * （这里不直接写日志）。
 * </p>
 */
public final class SubjectResolver {
    private final SubjectDomainService subjects;
    private final PermissionConflictDomainService conflicts;

    public SubjectResolver(SubjectDomainService subjects, PermissionConflictDomainService conflicts) {
        this.subjects = Objects.requireNonNull(subjects);
        this.conflicts = Objects.requireNonNull(conflicts);
    }

    /** 每次执行解析一次；解析结果与互斥命中写入运行态。 */
    void resolve(RunContext run) {
        if (run.subject() instanceof Roles roles) {
            run.resolveSubject(roles.roleIds(), SubjectResolution.EXPLICIT_ROLES);
            return;
        }
        User user = (User) run.subject();
        Set<Long> held = subjects.resolveEffectiveRoles(run.tenantId(), user.userId());
        if (held.isEmpty()) {
            run.resolveSubject(Set.of(), SubjectResolution.USER_EFFECTIVE_WITH_MUTEX);
            return;
        }
        RoleMutexComputation computed = conflicts.computeRoleMutex(run.tenantId(), held);
        run.roleHits(computed.hits());
        run.resolveSubject(computed.keptRoleIds(), SubjectResolution.USER_EFFECTIVE_WITH_MUTEX);
    }
}
