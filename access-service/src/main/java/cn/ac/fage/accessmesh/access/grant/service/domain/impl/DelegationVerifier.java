package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;

import java.util.Map;
import java.util.Set;

/**
 * 授权计划预检组件四（包私有，仅依赖 {@link PermissionGrantDomainService}）：委托校验。
 * <p>
 * 对 creates 与 updates 收集的全部委托键同批校验操作者是否具备转授资格。
 * </p>
 */
final class DelegationVerifier {

    private final PermissionGrantDomainService permissionGrantDomainService;

    DelegationVerifier(PermissionGrantDomainService permissionGrantDomainService) {
        this.permissionGrantDomainService = permissionGrantDomainService;
    }

    /** 阶段 10 委托校验：creates 与 updates 的委托键同批校验。 */
    void check(GrantPlanContext ctx) {
        Set<PermissionGrantDomainService.GrantCheckKey> keys = ctx.delegationKeys;
        if (keys.isEmpty()) {
            return;
        }
        // 结果键=GrantCheckKey 元组本身（T-PERM-096：旧五段拼接串有碰撞对无法区分）；
        // 拒绝 message 中以 record toString 呈现完整键（契约锁 "Cannot delegate <key>; reason=" 形态）
        Map<PermissionGrantDomainService.GrantCheckKey, PermissionGrantDomainService.GrantCheckResult> results =
            permissionGrantDomainService.checkCanGrant(ctx.tenantId, ctx.subjectId, keys, ctx.domainCode);
        for (PermissionGrantDomainService.GrantCheckKey key : keys) {
            PermissionGrantDomainService.GrantCheckResult result = results.get(key);
            if (result == null || !result.canGrant()) {
                throw GrantPlanContext.biz(AccessErrorCode.GRANT_CANNOT_DELEGATE,
                    "Cannot delegate " + key
                        + "; reason=" + (result == null ? "UNKNOWN" : result.reason()));
            }
        }
    }
}
