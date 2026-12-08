package cn.ac.fage.accessmesh.access.engine.query;

import java.util.List;
import java.util.Set;
import java.util.Map;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;

/**
 * 结果可选块（T-PERM-082，设计 §3.3）。
 * <p>
 * 用 loadedSections 区分「没有请求」与「请求后为空」；不返回 RunState、
 * ORM 可变实体或缓存对象。拒绝项公开命中集保持空。
 * 阶段事实、描述与展示均为不可变快照，不返回 ORM/缓存对象。
 * TRACE 块（T-PERM-088）为真实执行解释：复用已完成的阶段事实与命中规则，
 * 不用另一时刻重评条件、不补跑短路阶段；内含角色/授权 ID 等敏感字段——
 * 引擎侧门禁暂缓（2026-09-26 用户拍板，登记 docs/pending-problems.md），
 * 消费方接线（T-PERM-089+）前不得将本块透出到普通外部响应。
 * </p>
 *
 * @param loadedSections        本次装载的输出块集合；null 归一为空集
 * @param matchedRoleIds        命中角色 id；null 归一为空
 * @param matchedPermissionIds  命中权限 id；null 归一为空
 * @param stageFacts            按实际执行顺序保留的阶段事实；档位由 loadedSections 表达
 * @param descriptions          不可变描述与额外操作定义
 * @param effectiveOperations   评估后授权的有效操作投影
 * @param presentation          评估后授权的展示方向投影
 * @param parentCheck           已执行父判断的命中操作摘要；未执行时为空
 * @param trace                 真实执行解释块；未请求时为空
 */
public record ResultDetails(Set<DetailSection> loadedSections, List<Long> matchedRoleIds,
                            List<Long> matchedPermissionIds, List<StageFacts> stageFacts,
                            Descriptions descriptions, List<EffectiveOperationEntry> effectiveOperations,
                            List<PresentationEntry> presentation, ParentCheckSummary parentCheck,
                            ExecutionTrace trace) {

    public ResultDetails {
        loadedSections = loadedSections == null ? Set.of() : Set.copyOf(loadedSections);
        matchedRoleIds = matchedRoleIds == null ? List.of() : List.copyOf(matchedRoleIds);
        matchedPermissionIds = matchedPermissionIds == null ? List.of() : List.copyOf(matchedPermissionIds);
        stageFacts = stageFacts == null ? List.of() : List.copyOf(stageFacts);
        descriptions = descriptions == null ? Descriptions.empty() : descriptions;
        effectiveOperations = effectiveOperations == null ? List.of() : List.copyOf(effectiveOperations);
        presentation = presentation == null ? List.of() : List.copyOf(presentation);
        parentCheck = parentCheck == null ? ParentCheckSummary.empty() : parentCheck;
        trace = trace == null ? ExecutionTrace.empty() : trace;
    }

    public ResultDetails(Set<DetailSection> sections, List<Long> roles, List<Long> permissions, List<StageFacts> facts) {
        this(sections, roles, permissions, facts, Descriptions.empty(), List.of(), List.of(),
            ParentCheckSummary.empty(), ExecutionTrace.empty());
    }

    public ResultDetails(Set<DetailSection> loadedSections, List<Long> matchedRoleIds, List<Long> matchedPermissionIds) {
        this(loadedSections, matchedRoleIds, matchedPermissionIds, List.of());
    }

    /** 空详情（拒绝/短路项缺省形态）。 */
    public static ResultDetails empty() {
        return new ResultDetails(Set.of(), List.of(), List.of());
    }

    /** 父要求中实际命中的操作码；不包含父权限 ID，不重新执行父判断。 */
    public record ParentCheckSummary(List<String> matchedOperationCodes) {
        public ParentCheckSummary { matchedOperationCodes = List.copyOf(matchedOperationCodes); }
        static ParentCheckSummary empty() { return new ParentCheckSummary(List.of()); }
    }

    /**
     * 真实执行解释（TRACE，T-PERM-088，设计 §3.3/§6.1）。
     * <p>
     * 只解释本次实际执行：阶段事实、真实命中规则与主体解析结果为已完成计算的快照，
     * 不重评条件、不补跑短路阶段（短路仅见 coverage.skippedStages，本块不虚构条目）。
     * 含角色/授权 ID 等敏感字段——仅限内部诊断消费，见类级注释门禁暂缓说明。
     * </p>
     *
     * @param resolvedRoleIds 主体解析后角色集（User 经 ROLE_MUTEX 双删；Roles 视角原样）
     * @param roleMutexHits   主体解析删除的角色互斥对（敏感）
     * @param stages          实际执行阶段的解释条目（未执行阶段不出现）
     * @param parents         本项共享父判定的内部证据标识、受影响根项与命中权限 ID
     */
    public record ExecutionTrace(List<Long> resolvedRoleIds, List<RolePairHit> roleMutexHits,
                                 List<StageTrace> stages, List<ParentTrace> parents) {
        public ExecutionTrace {
            resolvedRoleIds = resolvedRoleIds == null ? List.of() : List.copyOf(resolvedRoleIds);
            roleMutexHits = roleMutexHits == null ? List.of() : List.copyOf(roleMutexHits);
            stages = stages == null ? List.of() : List.copyOf(stages);
            parents = parents == null ? List.of() : List.copyOf(parents);
        }
        static ExecutionTrace empty() { return new ExecutionTrace(List.of(), List.of(), List.of(), List.of()); }

        /** 角色互斥命中对（敏感）。 */
        public record RolePairHit(long firstRoleId, long secondRoleId) {}

        /** 一个实际执行阶段的解释：raw/retained 引用阶段事实同源快照，规则为真实命中。 */
        public record StageTrace(Stage stage, List<GrantFact> rawAfterContext,
                                 List<GrantFact> retainedAfterEvaluation,
                                 List<BatchPermMutexEvaluator.MutexRuleRef> triggeredRules) {
            public StageTrace {
                rawAfterContext = rawAfterContext == null ? List.of() : List.copyOf(rawAfterContext);
                retainedAfterEvaluation = retainedAfterEvaluation == null ? List.of() : List.copyOf(retainedAfterEvaluation);
                triggeredRules = triggeredRules == null ? List.of() : List.copyOf(triggeredRules);
            }
        }

        /** 共享父判定解释（敏感：父命中权限 ID 仅限诊断）。 */
        public record ParentTrace(String evidenceItemId, List<String> affectedRootItemKeys,
                                  List<Long> matchedPermissionIds) {
            public ParentTrace {
                affectedRootItemKeys = affectedRootItemKeys == null ? List.of() : List.copyOf(affectedRootItemKeys);
                matchedPermissionIds = matchedPermissionIds == null ? List.of() : List.copyOf(matchedPermissionIds);
            }
        }
    }

    /** raw 超集的描述与额外要求的操作定义；未找到的要求不在 requestedOperations 中。 */
    public record Descriptions(Map<Long, ResourceDescription> resources, Map<Long, RoleDescription> roles,
                               Map<Long, OperationDefinition> operations,
                               Map<TypeOperation, OperationDefinition> requestedOperations,
                               Map<Integer, List<ResourceDescription>> exclusiveScopes) {
        public Descriptions {
            // 保持装载顺序的只读视图：消费方按目录顺序展开覆盖操作，输出需要稳定
            var orderedResources = new java.util.LinkedHashMap<Long, ResourceDescription>();
            resources.forEach(orderedResources::put);
            resources = java.util.Collections.unmodifiableMap(orderedResources);
            var orderedRoles = new java.util.LinkedHashMap<Long, RoleDescription>();
            roles.forEach(orderedRoles::put);
            roles = java.util.Collections.unmodifiableMap(orderedRoles);
            var orderedOperations = new java.util.LinkedHashMap<Long, OperationDefinition>();
            operations.forEach(orderedOperations::put);
            operations = java.util.Collections.unmodifiableMap(orderedOperations);
            var orderedRequested = new java.util.LinkedHashMap<TypeOperation, OperationDefinition>();
            requestedOperations.forEach(orderedRequested::put);
            requestedOperations = java.util.Collections.unmodifiableMap(orderedRequested);
            var scopes = new java.util.LinkedHashMap<Integer, List<ResourceDescription>>();
            exclusiveScopes.forEach((type, rows) -> scopes.put(type, List.copyOf(rows)));
            exclusiveScopes = java.util.Collections.unmodifiableMap(scopes);
        }
        public Descriptions(Map<Long, ResourceDescription> resources, Map<Long, RoleDescription> roles,
                            Map<Long, OperationDefinition> operations, Map<TypeOperation, OperationDefinition> requestedOperations) {
            this(resources, roles, operations, requestedOperations, Map.of());
        }
        static Descriptions empty() { return new Descriptions(Map.of(), Map.of(), Map.of(), Map.of()); }
    }

    public record ResourceDescription(Long id, Integer resourceType, String code, String codeType, String name,
                                      Long parentId, String path, Integer status, String ownerServiceCode,
                                      String maintainSource, String extra) {
        static ResourceDescription from(ResourceEntity row) {
            return new ResourceDescription(row.getId(), row.getResourceType(), row.getCode(), row.getCodeType(),
                row.getName(), row.getParentId(), row.getPath(), row.getStatus(), row.getOwnerServiceCode(),
                row.getMaintainSource(), row.getExtra());
        }
    }

    public record RoleDescription(Long id, Integer roleType, String externalId, String name) {
        static RoleDescription from(AbstractRole row) {
            return new RoleDescription(row.getId(), row.getRoleType(), row.getExternalId(), row.getName());
        }
    }

    /**
     * 覆盖操作保留真实授权引用；不把不同角色/条件/父绑定的授权合成一行。
     * derivation 优先保留 PARENT/CHILD；操作覆盖应比较 grantedOperationCode 与 operationCode，
     * 不能仅筛选 OPERATION_COVERAGE（该标记只用于源资源上的覆盖行）。
     * operationPermissionId 为授权行直接授予的操作，operationCode/coveredOperationId 为其传递覆盖到的操作。
     */
    public record EffectiveOperationEntry(Long sourcePermissionId, Long sourceRoleId, Long displayedEntityId,
                                          PresentationEntry.Derivation derivation, Integer resourceType,
                                          Long operationPermissionId, String grantedOperationCode,
                                          String operationCode, Long coveredOperationId) {}

    /** 输出块（与 OutputSpec 请求面对齐）。 */
    public enum DetailSection {

        /** 命中 ID 块。 */
        MATCHED_IDS,

        /** 已执行的父判断摘要；没有该块时见 coverage.parentCheck 的未触发状态。 */
        PARENT_CHECK,

        /** 评估后事实块。 */
        FACTS_KEPT,

        /** 上下文绑定后原始事实块。 */
        FACTS_RAW,

        /** 描述块。 */
        DESCRIPTIONS,

        /** 有效操作展开块。 */
        EFFECTIVE_OPERATIONS,

        /** 展示父/子展开块。 */
        PRESENTATION,

        /** TRACE 块（仅受权诊断）。 */
        TRACE
    }
}
