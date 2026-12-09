package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.Descriptions;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 数据范围查询结果：每个范围要求一组四态分组，另附本次读取与评估的事实。
 *
 * @param executionId            本次执行标识
 * @param evaluatedAt            固定评估时刻
 * @param status                 整体状态：无角色 / 主资源权限判定未通过 / 已给出分组
 * @param matchedParentOperations 主资源上实际通过的父操作码（整体拒绝时为空）
 * @param raw                    主资源上下文绑定后、评估前的候选事实（整体拒绝时为空）
 * @param retained               评估后保留的事实（整体拒绝时为空）
 * @param descriptions           描述块（资源、角色、操作定义、专属范围）
 * @param groups                 每个范围要求一组，保持请求顺序；整体拒绝时全部为 DENIED
 */
public record ScopeResult(String executionId, LocalDateTime evaluatedAt, ScopeStatus status,
                          List<String> matchedParentOperations, List<GrantFact> raw, List<GrantFact> retained,
                          Descriptions descriptions, List<ScopeGroup> groups) {

    public ScopeResult {
        Objects.requireNonNull(status, "status 不能为空");
        matchedParentOperations = matchedParentOperations == null ? List.of() : List.copyOf(matchedParentOperations);
        raw = raw == null ? List.of() : List.copyOf(raw);
        retained = retained == null ? List.of() : List.copyOf(retained);
        descriptions = descriptions == null ? Descriptions.empty() : descriptions;
        groups = groups == null ? List.of() : List.copyOf(groups);
    }

    /** 数据范围查询的整体状态。 */
    public enum ScopeStatus {

        /** 主体无有效角色。 */
        NO_ROLE,

        /** 主资源权限判定未通过，范围不收集。 */
        NO_PERMISSION,

        /** 已按范围要求给出四态分组。 */
        GRANTED
    }
}
