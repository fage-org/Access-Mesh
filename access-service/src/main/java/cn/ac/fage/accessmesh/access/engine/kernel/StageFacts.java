package cn.ac.fage.accessmesh.access.engine.kernel;

import java.util.List;
import java.util.Objects;

/** 一次实际完成阶段的不可变事实：主资源上下文绑定后的原始候选，与条件/互斥求值后保留的事实。 */
public record StageFacts(Stage stage, List<GrantFact> rawAfterContext,
                         List<GrantFact> retainedAfterEvaluation, Status stageStatus) {
    public StageFacts {
        Objects.requireNonNull(stage);
        Objects.requireNonNull(stageStatus);
        rawAfterContext = List.copyOf(rawAfterContext);
        retainedAfterEvaluation = List.copyOf(retainedAfterEvaluation);
    }

    public enum Status { PRESENT, FILTERED_EMPTY, NO_MATCH }
}
