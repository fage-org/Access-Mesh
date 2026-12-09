package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;

/**
 * 在线操作准入请求（服务在线 {@code interfaceAdmission}）。
 * <p>
 * 只问「主体能否进入某个操作」：不执行权限互斥、不做资源树闭包，也不证明任一实例已完整鉴权——
 * 调用方拿到可进入后仍须对具体资源做最终判定。
 * </p>
 *
 * @param tenantId      可信租户上下文 ID，正数
 * @param subject       评估主体
 * @param callerContext 可信调用上下文（条件评估输入）
 * @param requirement   准入要求的类型—操作配对，非空且两个码都不是空白
 */
public record AdmissionCheckRequest(long tenantId, Subject subject, CallerContext callerContext,
                                    TypeOperation requirement) {

    public AdmissionCheckRequest {
        ExecutorRequests.requireOperation(requirement, "准入要求的类型码与操作码不能为空");
    }
}
