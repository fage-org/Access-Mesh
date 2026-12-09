package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator.MutexRuleRef;
import cn.ac.fage.accessmesh.access.engine.kernel.ConflictEvidence.RolePair;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.SubjectResolution;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;

import java.util.List;

/**
 * 判定的诊断轨迹：只解释本次实际执行，不重新评估条件，也不补跑被跳过的阶段。
 * <p>
 * 含角色、授权行等内部 ID，仅供受信内部代码与测试消费；外部接口不透传。
 * </p>
 *
 * @param subjectResolution 主体解析方式
 * @param resolvedRoleIds   主体解析后的角色集
 * @param roleMutexHits     角色互斥剔除的角色对
 * @param stages            实际执行阶段的解释条目（被跳过的阶段不出现）
 * @param parent            本次引用的主资源权限判定；未触发时为 null
 */
public record DecisionExplain(SubjectResolution subjectResolution, List<Long> resolvedRoleIds,
                              List<RolePair> roleMutexHits, List<StageTrace> stages, ParentTrace parent) {
    public DecisionExplain {
        resolvedRoleIds = resolvedRoleIds == null ? List.of() : List.copyOf(resolvedRoleIds);
        roleMutexHits = roleMutexHits == null ? List.of() : List.copyOf(roleMutexHits);
        stages = stages == null ? List.of() : List.copyOf(stages);
    }

    /** 一个实际执行阶段：原始候选与保留事实，以及真实命中的权限互斥规则。 */
    public record StageTrace(Stage stage, List<GrantFact> rawAfterContext,
                             List<GrantFact> retainedAfterEvaluation, List<MutexRuleRef> triggeredRules) {
        public StageTrace {
            rawAfterContext = rawAfterContext == null ? List.of() : List.copyOf(rawAfterContext);
            retainedAfterEvaluation = retainedAfterEvaluation == null ? List.of() : List.copyOf(retainedAfterEvaluation);
            triggeredRules = triggeredRules == null ? List.of() : List.copyOf(triggeredRules);
        }
    }

    /** 共享的主资源权限判定：内部标识、引用它的根项、是否通过，以及实际通过的主授权 ID 与父操作码。 */
    public record ParentTrace(String evaluationId, List<String> affectedRootKeys, boolean passed,
                              List<Long> matchedPermissionIds, List<String> matchedOperationCodes) {
        public ParentTrace {
            affectedRootKeys = affectedRootKeys == null ? List.of() : List.copyOf(affectedRootKeys);
            matchedPermissionIds = matchedPermissionIds == null ? List.of() : List.copyOf(matchedPermissionIds);
            matchedOperationCodes = matchedOperationCodes == null ? List.of() : List.copyOf(matchedOperationCodes);
        }
    }
}
