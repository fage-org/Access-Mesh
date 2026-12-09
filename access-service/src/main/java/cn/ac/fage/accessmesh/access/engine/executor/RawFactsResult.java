package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 原始授权行读取结果（未评估）。
 *
 * @param executionId 本次执行标识
 * @param evaluatedAt 固定评估时刻
 * @param status      聚合状态：无角色为 NO_ROLE，其余按有无授权行
 * @param facts       主体的原始授权行（保留存储形态的条件、互斥相关字段，未做任何评估）
 */
public record RawFactsResult(String executionId, LocalDateTime evaluatedAt, CollectionStatus status,
                             List<GrantFact> facts) {

    public RawFactsResult {
        Objects.requireNonNull(status, "status 不能为空");
        facts = facts == null ? List.of() : List.copyOf(facts);
    }
}
