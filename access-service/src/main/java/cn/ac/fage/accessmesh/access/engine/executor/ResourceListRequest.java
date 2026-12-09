package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;

/**
 * 可访问资源清单请求（服务 {@code auth/query-resources}、有效权限视图与权限码聚合、菜单派生）。
 * <p>
 * 清单固定读取 {@code ROLE_PERM_SNAPSHOT} 并做完整评估（先条件、后权限互斥）；
 * 需要未评估的原始行或直查数据库的调用方改用 {@link RawFactsRequest}。
 * </p>
 *
 * @param tenantId      可信租户上下文 ID，正数
 * @param subject       评估主体
 * @param callerContext 可信调用上下文（条件评估输入）
 * @param expansion     展示方向：授予实例的父/子是否在展示面展开（只影响展示，不影响评估）
 */
public record ResourceListRequest(long tenantId, Subject subject, CallerContext callerContext,
                                  PresentationExpansion expansion) {

    public ResourceListRequest {
        ExecutorRequests.require(expansion, "expansion 不能为空");
    }

    /** 不做展示展开的清单请求。 */
    public static ResourceListRequest of(long tenantId, Subject subject, CallerContext callerContext) {
        return new ResourceListRequest(tenantId, subject, callerContext, PresentationExpansion.NONE);
    }
}
