package cn.ac.fage.accessmesh.access.user.service.domain;

import cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.role.entity.UserRole;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.user.mapper.SysUserMapper;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 原生账号与内置角色成员的持久化连续性守卫；不替代 QueryGate 操作者门禁。 */
@Service
public class TenantAdminContinuityDomainService {
    private final SysUserMapper users;
    private final AbstractUserMapper subjects;
    private final SubjectDomainService roles;
    private final TypeResolutionService types;

    public TenantAdminContinuityDomainService(SysUserMapper users, AbstractUserMapper subjects,
                                       SubjectDomainService roles, TypeResolutionService types) {
        this.users = users;
        this.subjects = subjects;
        this.roles = roles;
        this.types = types;
    }

    public record Member(Long bindingId, Long userId, Long relationId,
                         LocalDateTime validFrom, LocalDateTime validTo) {}
    public record Snapshot(Long tenantId, Long roleId, boolean roleEnabled, List<Member> members,
                           Set<Long> qualifiedUserIds, LocalDateTime evaluatedAt) {}

    public boolean isProtectedRole(Snapshot snapshot, Long roleId) {
        return roleId != null && roleId.equals(snapshot.roleId());
    }

    /** 与有关写操作同事务；组织/角色树锁先取，本锁先于 RESOURCE_ENTITY 树锁。 */
    public Snapshot begin(Long tenantId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("保底管理员守卫必须在写事务中调用");
        }
        roles.lockUserWrites(tenantId);
        return snapshot(tenantId, LocalDateTime.now());
    }

    public Snapshot snapshot(Long tenantId, LocalDateTime evaluatedAt) {
        Integer roleType = types.resolveTypeValue(tenantId, "role_type", BootstrapGraphDefinition.ADMIN_ROLE_TYPE_CODE);
        var role = roleType == null ? null : roles.findRoleByIdentity(tenantId, roleType, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        if (role == null) return new Snapshot(tenantId, null, false, List.of(), Set.of(), evaluatedAt);
        List<UserRole> bindings = roles.findRoleBindings(tenantId, role.getId());
        Set<Long> ids = bindings.stream().map(UserRole::getAbstractUserId).collect(Collectors.toSet());
        if (ids.isEmpty()) return new Snapshot(tenantId, role.getId(), Integer.valueOf(1).equals(role.getStatus()),
            List.of(), Set.of(), evaluatedAt);
        Integer localUserType = types.resolveTypeValue(tenantId, "user_type", LocalProjectionOwner.SUBJECT_LOCAL_USER);
        Map<Long, SysUser> accounts = new java.util.HashMap<>();
        Set<Long> enabledSubjects = new java.util.HashSet<>();
        SqlBatches.forEach(List.copyOf(ids), batch -> {
            Set<Long> batchIds = Set.copyOf(batch);
            users.selectValidByIds(tenantId, batchIds).forEach(account -> accounts.put(account.getId(), account));
            subjects.selectValidByIds(tenantId, batchIds).stream()
                .filter(subject -> Boolean.TRUE.equals(subject.getEnabled()) && localUserType != null
                    && localUserType.equals(subject.getUserType())
                    && String.valueOf(subject.getId()).equals(subject.getExternalId()))
                .map(subject -> subject.getId()).forEach(enabledSubjects::add);
        });
        List<Member> members = bindings.stream()
            .map(binding -> new Member(binding.getId(), binding.getAbstractUserId(), binding.getRelationId(),
                binding.getValidFrom(), binding.getValidTo()))
            .sorted(Comparator.comparing(Member::bindingId)).toList();
        boolean enabled = Integer.valueOf(1).equals(role.getStatus());
        Set<Long> qualified = members.stream().filter(member -> enabled && accounts.containsKey(member.userId())
                && Integer.valueOf(1).equals(accounts.get(member.userId()).getStatus())
                && enabledSubjects.contains(member.userId()) && member.relationId() == null && member.validTo() == null
                && (member.validFrom() == null || !member.validFrom().isAfter(evaluatedAt)))
            .map(Member::userId).collect(Collectors.toSet());
        return new Snapshot(tenantId, role.getId(), enabled, members, qualified, evaluatedAt);
    }

    /** 主事务内校验最终状态，失败整体回滚；不影响无关租户或尚未初始化的固定图。 */
    public Snapshot finish(Snapshot before) {
        Snapshot after = snapshot(before.tenantId(), before.evaluatedAt());
        boolean roleRemoved = before.roleId() != null
            && (!Objects.equals(before.roleId(), after.roleId()) || (before.roleEnabled() && !after.roleEnabled()));
        if ((!before.qualifiedUserIds().isEmpty() || roleRemoved) && after.qualifiedUserIds().isEmpty()) {
            throw new BizException(AccessErrorCode.TENANT_LAST_ADMIN.getCode(), AccessErrorCode.TENANT_LAST_ADMIN.getMessage());
        }
        return after;
    }
}
