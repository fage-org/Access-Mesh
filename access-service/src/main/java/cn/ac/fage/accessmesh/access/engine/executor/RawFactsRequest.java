package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;

/**
 * 原始授权行读取请求（服务 {@code checkCanGrant} 等配置面口径）。
 * <p>
 * 只读取、不评估：条件与权限互斥都不执行，返回存储形态的原始授权行，因此不携带调用上下文。
 * 读取来源必须显式给出——写校验面（转授资格）传 {@link ReadMode#FRESH_DB}，
 * 不得读可能滞后于撤权的快照。
 * </p>
 *
 * @param tenantId 可信租户上下文 ID，正数
 * @param subject  评估主体
 * @param readMode 读取来源，非空
 */
public record RawFactsRequest(long tenantId, Subject subject, ReadMode readMode) {

    public RawFactsRequest {
        ExecutorRequests.require(readMode, "readMode 不能为空");
    }
}
