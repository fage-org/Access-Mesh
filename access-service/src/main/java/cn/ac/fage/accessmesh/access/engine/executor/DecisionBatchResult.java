package cn.ac.fage.accessmesh.access.engine.executor;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次判定请求的结果。
 *
 * @param executionId 本次执行标识
 * @param evaluatedAt 固定评估时刻（全部目标、父判定与条件评估共用）
 * @param outcomes    目标键 → 判定结果，保持请求顺序
 */
public record DecisionBatchResult(String executionId, LocalDateTime evaluatedAt,
                                  Map<String, DecisionOutcome> outcomes) {

    public DecisionBatchResult {
        outcomes = Collections.unmodifiableMap(new LinkedHashMap<>(outcomes));
    }

    /** 按目标键取结果；不存在时为 null。 */
    public DecisionOutcome outcome(String key) {
        return outcomes.get(key);
    }
}
