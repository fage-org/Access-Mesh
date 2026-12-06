package cn.ac.fage.accessmesh.access.tenant.service.impl;

import cn.ac.fage.accessmesh.access.infrastructure.PasswordResetLockSupport;
import cn.ac.fage.accessmesh.access.audit.aop.OperationLog;
import cn.ac.fage.accessmesh.access.audit.service.domain.PlatformAuditDomainService;
import cn.ac.fage.accessmesh.access.auth.security.LoginFailureStore;
import cn.ac.fage.accessmesh.access.auth.security.PlatformAccountGuard;
import cn.ac.fage.accessmesh.access.bootstrap.AccessBootstrapInitializer;
import cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition;
import cn.ac.fage.accessmesh.access.bootstrap.TenantBaselineInitializer;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.CredentialPasswords;
import cn.ac.fage.accessmesh.access.infrastructure.util.PageUtil;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantAdminPasswordResp;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantCreateReq;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantCreatedResp;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantNameReq;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantPageReq;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantResp;
import cn.ac.fage.accessmesh.access.tenant.dto.TenantStatusReq;
import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAppService;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateFacts;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateRepairAppService;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import cn.ac.fage.accessmesh.access.tenant.service.TenantSessionCredentials;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.perm.common.dto.resp.PageResp;
import cn.dev33.satoken.secure.BCrypt;
import com.mybatisflex.core.util.UpdateEntity;
import org.postgresql.util.PSQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 开通和状态变更拥有显式提交边界，数据库与审计先提交，再发布运行时门禁。
 * <p>
 * 门禁协议（T-ACCESS-167）：启停变更在租户行锁内先写预阻断记录，提交后按 gate_revision 严格大于的条件发布；
 * 发布被更新的状态取代时抛出门禁未就绪，不把「启用已登记」报告为「访问已恢复」。
 * </p>
 */
@Service
public class TenantAppServiceImpl implements TenantAppService {
    private static final Logger log = LoggerFactory.getLogger(TenantAppServiceImpl.class);

    /** 首管理员重置的审计 updated_by：平台编排经种子作用域写目标租户，非租户用户 */
    private static final long PLATFORM_ACTOR_ID = 0L;

    private final TenantDomainService tenants;
    private final PlatformAccountGuard guard;
    private final UserDomainService users;
    private final TenantBaselineInitializer baseline;
    private final AccessBootstrapInitializer graph;
    private final PlatformAuditDomainService audit;
    private final RedisTenantGateStore gates;
    private final TenantGateRepairAppService repair;
    private final TenantSessionCredentials sessionCredentials;
    private final LoginFailureStore failures;
    private final PasswordResetLockSupport passwordResetLocks;
    private final TransactionTemplate transaction;

    public TenantAppServiceImpl(TenantDomainService tenants, PlatformAccountGuard guard, UserDomainService users,
                                TenantBaselineInitializer baseline, AccessBootstrapInitializer graph,
                                PlatformAuditDomainService audit, RedisTenantGateStore gates,
                                TenantGateRepairAppService repair,
                                TenantSessionCredentials sessionCredentials,
                                LoginFailureStore failures, PlatformTransactionManager manager,
                                PasswordResetLockSupport passwordResetLocks) {
        this.tenants = tenants;
        this.guard = guard;
        this.users = users;
        this.baseline = baseline;
        this.graph = graph;
        this.audit = audit;
        this.gates = gates;
        this.repair = repair;
        this.sessionCredentials = sessionCredentials;
        this.failures = failures;
        this.passwordResetLocks = passwordResetLocks;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public PageResp<TenantResp> page(TenantPageReq req) {
        guard.requireOperator();
        int number = PageUtil.pageNum(req.pageNum()), size = PageUtil.pageSize(req.pageSize());
        int offset = PageUtil.offset(number, size);
        List<SysTenant> rows = tenants.page(req.keyword(), offset, size);
        Map<Long, TenantGateState> states = readStates(rows.stream().map(SysTenant::getId).toList());
        var items = rows.stream().map(row -> TenantResp.from(row, runtimeState(row, states))).toList();
        long total = tenants.count(req.keyword());
        return new PageResp<>(items, total, number, size, PageUtil.hasNext(offset, items.size(), total));
    }

    @Override
    public TenantResp detail(long id) {
        guard.requireOperator();
        SysTenant row = requireTenant(id);
        return TenantResp.from(row, runtimeState(row, readStates(List.of(id))));
    }

    @Override
    @OperationLog(action = "TENANT_CREATE", targetType = "sys_tenant", targetId = "#req.code()")
    public TenantCreatedResp create(TenantCreateReq req) {
        requireOwnTransaction();
        guard.requireOperator();
        String password = CredentialPasswords.generate();
        SysTenant tenant;
        try {
            // 新租户在提交前没有读者：无需预阻断，提交后发布启用状态，失败由读路径按需回源补齐
            tenant = Objects.requireNonNull(transaction.execute(status -> {
                var actor = guard.requireOperator();
                if (tenants.codeExists(req.code())) throw error(AccessErrorCode.TENANT_CODE_EXISTS);
                SysTenant row = new SysTenant();
                row.setCode(req.code());
                row.setName(req.name());
                row.setCreatedBy(actor.id());
                row.setUpdatedBy(actor.id());
                tenants.insert(row);
                baseline.initialize(row.getId());
                graph.initialize(row.getId(), password);
                SysUser admin = users.lockValidByUsername(row.getId(), BootstrapGraphDefinition.ADMIN_USERNAME);
                if (admin == null) throw new IllegalStateException("tenant bootstrap did not create administrator");
                tenants.attachAdmin(row.getId(), admin.getId());
                audit.record(actor, row.getId(), "sys_tenant", String.valueOf(row.getId()),
                    "TENANT_CREATE", "SUCCESS", "租户标准图创建完成");
                return requireTenant(row.getId());
            }));
        } catch (RuntimeException exception) {
            if (isTenantCodeConflict(exception)) throw error(AccessErrorCode.TENANT_CODE_EXISTS);
            throw exception;
        }
        publish(tenant);
        return new TenantCreatedResp(TenantResp.from(tenant, TenantGateFacts.of(tenant)),
            BootstrapGraphDefinition.ADMIN_USERNAME, password);
    }

    @Override
    @OperationLog(action = "TENANT_UPDATE", targetType = "sys_tenant", targetId = "#req.id()")
    public void updateName(TenantNameReq req) {
        requireOwnTransaction();
        guard.requireOperator();
        transaction.executeWithoutResult(status -> {
            tenants.lock(req.id());
            var actor = guard.requireOperator();
            tenants.updateName(req.id(), req.name(), actor.id());
            audit.record(actor, req.id(), "sys_tenant", String.valueOf(req.id()),
                "TENANT_UPDATE", "SUCCESS", "更新租户名称");
        });
    }

    @Override
    @OperationLog(action = "TENANT_STATUS_CHANGE", targetType = "sys_tenant", targetId = "#req.id()")
    public TenantResp updateStatus(TenantStatusReq req) {
        requireOwnTransaction();
        guard.requireOperator();
        if (req.status() == null || (req.status() != 0 && req.status() != 1)) {
            throw error(AccessErrorCode.ADMIN_INVALID_PARAM);
        }
        AtomicBoolean blocked = new AtomicBoolean(false);
        StatusChange change;
        try {
            change = Objects.requireNonNull(transaction.execute(status -> {
                tenants.lock(req.id());
                var actor = guard.requireOperator();
                // 行锁内读到的即最新事实（锁查询已清理 MyBatis 会话缓存）；状态不变时不触碰门禁。
                SysTenant before = requireTenant(req.id());
                boolean changed = !Objects.equals(before.getStatus(), req.status());
                if (changed) {
                    block(req.id(), before);
                    blocked.set(true);
                }
                tenants.updateStatus(req.id(), req.status(), actor.id());
                audit.record(actor, req.id(), "sys_tenant", String.valueOf(req.id()),
                    req.status() == 0 ? "TENANT_DISABLE" : "TENANT_ENABLE_REQUESTED", "SUCCESS",
                    req.status() == 0 ? "租户停用已提交" : "租户启用已登记，待门禁就绪");
                return new StatusChange(requireTenant(req.id()), changed);
            }));
        } catch (RuntimeException exception) {
            if (blocked.get()) {
                repairAfterRollback(req.id());
            }
            throw exception;
        }
        if (change.changed()) publish(change.tenant());
        Map<Long, TenantGateState> states = change.changed() ? null : readStates(List.of(req.id()));
        return TenantResp.from(change.tenant(), change.changed() ? TenantGateFacts.of(change.tenant())
            : runtimeState(change.tenant(), states));
    }

    @Override
    @OperationLog(action = "TENANT_ADMIN_PASSWORD_RESET", targetType = "sys_tenant", targetId = "#id")
    public TenantAdminPasswordResp resetAdminPassword(long id) {
        requireOwnTransaction();
        guard.requireOperator();
        var reset = Objects.requireNonNull(transaction.execute(status -> {
            SysTenant before = requireTenant(id);
            if (before.getAdminUserId() == null) throw error(AccessErrorCode.ADMIN_USER_NOT_FOUND);
            // 与租户内重置共用目标用户锁，先于可能阻塞的租户/用户行锁。
            passwordResetLocks.lockTenantUser(id, before.getAdminUserId());
            tenants.lock(id);
            var actor = guard.requireOperator();
            SysTenant tenant = requireTenant(id);
            SysUser admin = tenant.getAdminUserId() == null ? null : users.lockValidById(id, tenant.getAdminUserId());
            if (admin == null) throw error(AccessErrorCode.ADMIN_USER_NOT_FOUND);
            String password = CredentialPasswords.generate();
            long credentialVersion = Objects.requireNonNull(admin.getCredentialVersion(), "credentialVersion") + 1;
            var previous = AccessRequestContext.snapshot();
            try {
                AccessRequestContext.bind(
                    RequestContext.task(id).withRequestId(previous == null ? null : previous.requestId()));
                SysUser patch = UpdateEntity.of(SysUser.class);
                patch.setId(admin.getId());
                patch.setPassword(BCrypt.hashpw(password));
                patch.setForceResetPwd(true);
                patch.setCredentialVersion(credentialVersion);
                patch.setUpdatedAt(LocalDateTime.now());
                patch.setUpdatedBy(PLATFORM_ACTOR_ID);
                users.update(patch);
                sessionCredentials.rotate(admin.getId(), credentialVersion);
            } finally {
                AccessRequestContext.restore(previous);
            }
            audit.record(actor, id, "sys_user", String.valueOf(admin.getId()),
                "TENANT_ADMIN_PASSWORD_RESET", "SUCCESS", "重置租户首管理员凭据");
            return new TenantAdminPasswordResp(admin.getUsername(), password, admin.getStatus());
        }));
        failures.clearTenant(id, reset.username());
        return reset;
    }

    private record StatusChange(SysTenant tenant, boolean changed) {}

    private SysTenant requireTenant(long id) {
        SysTenant row = tenants.findById(id);
        if (row == null) throw error(AccessErrorCode.TENANT_NOT_FOUND);
        return row;
    }

    /** 预阻断：行锁内、写入状态变更之前执行；失败则整个变更回滚。 */
    private void block(long id, SysTenant current) {
        try {
            gates.block(id, TenantGateFacts.of(current));
        } catch (RuntimeException exception) {
            throw new TenantGateUnavailableException(exception);
        }
    }

    /** 事务回滚后立即触发一次持行锁修复，消除遗留 BLOCKED 导致的持续回源穿透；失败只告警不覆盖原异常。 */
    private void repairAfterRollback(long tenantId) {
        try {
            repair.repair(List.of(tenantId));
        } catch (RuntimeException repairFailure) {
            log.warn("Immediate tenant gate repair after rollback failed tenantId={}", tenantId, repairFailure);
        }
    }

    /** 提交后发布；发布被拒且现存记录不是本次状态时，说明已被后续变更取代，不得报告为已就绪。 */
    private void publish(SysTenant tenant) {
        TenantGateState expected = TenantGateFacts.of(tenant);
        try {
            if (!gates.publish(tenant.getId(), expected)
                && !expected.equals(gates.read(tenant.getId()))) {
                throw new TenantGateUnavailableException();
            }
        } catch (TenantGateUnavailableException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new TenantGateUnavailableException(exception);
        }
    }

    /** 共享门禁记录；Redis 不可读时返回 null（访问状态一律显示未就绪），键缺失的租户不出现在结果中。 */
    private Map<Long, TenantGateState> readStates(List<Long> ids) {
        try {
            return gates.readAll(ids);
        } catch (RuntimeException exception) {
            log.warn("Tenant runtime state unavailable for platform view", exception);
            return null;
        }
    }

    /** 平台视图的访问状态输入：Redis 不可读传 null；其余交 TenantResp 按数据库事实判定一致性。 */
    private static TenantGateState runtimeState(SysTenant row, Map<Long, TenantGateState> states) {
        return states == null ? null : states.getOrDefault(row.getId(), TenantGateState.unavailable());
    }

    private static void requireOwnTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("tenant operation must own its commit boundary");
        }
    }

    private static boolean isTenantCodeConflict(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException sql && sql.getServerErrorMessage() != null
                && "uk_sys_tenant_code".equals(sql.getServerErrorMessage().getConstraint())) return true;
        }
        return false;
    }

    private static BizException error(AccessErrorCode code) {
        return new BizException(code.getCode(), code.getMessage());
    }
}
