package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 数据范围查询请求（服务 {@code auth/query-scopes}）。
 * <p>
 * 主资源权限判定与范围授权读取同源：两步都读 {@code readMode} 指定的同一份数据，
 * 不存在一步读快照、另一步直查数据库的分裂。
 * </p>
 *
 * @param tenantId      可信租户上下文 ID，正数
 * @param subject       评估主体
 * @param callerContext 可信调用上下文（条件评估输入）
 * @param parent        主资源上下文，非空
 * @param requirements  范围要求的类型—操作配对，非空且互不重复；结果按它逐项给出
 * @param readMode      主资源权限判定与范围授权共用的读取来源
 */
public record ScopeRequest(long tenantId, Subject subject, CallerContext callerContext, ParentRequirement parent,
                           List<TypeOperation> requirements, ReadMode readMode) {

    public ScopeRequest {
        ExecutorRequests.require(parent, "parent 不能为空");
        ExecutorRequests.require(readMode, "readMode 不能为空");
        if (requirements == null || requirements.isEmpty()) {
            throw new QueryValidationException("范围要求不能为空");
        }
        requirements.forEach(requirement ->
            ExecutorRequests.requireOperation(requirement, "范围要求的类型码与操作码不能为空"));
        requirements = List.copyOf(requirements);
        if (new LinkedHashSet<>(requirements).size() != requirements.size()) {
            throw new QueryValidationException("范围要求不得重复");
        }
    }

    /** 本次范围要求涉及的操作配对（去重，保持请求顺序）。 */
    public Set<TypeOperation> operations() {
        return new LinkedHashSet<>(requirements);
    }
}
