package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 准入候选批量收集请求（网关快照构建）。
 * <p>
 * 候选按条件身份完整保留、不按当前环境评估（快照在网关侧按真实请求评估），
 * 因此不携带调用上下文。
 * </p>
 *
 * @param tenantId     可信租户上下文 ID，正数
 * @param subject      评估主体
 * @param requirements 去重后的准入要求，非空；保持调用方给出的出现顺序（结果与快照候选按它输出）
 */
public record AdmissionCandidatesRequest(long tenantId, Subject subject, Set<TypeOperation> requirements) {

    public AdmissionCandidatesRequest {
        if (requirements == null || requirements.isEmpty()) {
            throw new QueryValidationException("准入要求不能为空");
        }
        // 保持出现顺序：无序不可变集合的迭代序随 JVM 启动变化，快照候选的输出序必须确定
        requirements = Collections.unmodifiableSet(new LinkedHashSet<>(requirements));
        requirements.forEach(requirement ->
            ExecutorRequests.requireOperation(requirement, "准入要求的类型码与操作码不能为空"));
    }
}
