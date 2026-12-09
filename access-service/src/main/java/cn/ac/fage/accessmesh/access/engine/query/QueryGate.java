package cn.ac.fage.accessmesh.access.engine.query;

import cn.ac.fage.accessmesh.access.engine.executor.DecisionBatchResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionRequest;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionTarget;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 判定面薄门面（T-PERM-089，设计 §6.5/§9.4）：管理面单点门禁与批量拒绝集合的
 * 唯一公开入口，内部把每个调用表达为一个判定目标交给判定执行器。
 * <p>
 * 方法形状沿旧四入口（hasPermissionByCode/hasPermissionByEntityId/getDeniedResourceCodes/
 * getDeniedEntityIds），消费方按 X03 等价迁移；本类仅依赖判定执行器与引擎共享词汇——禁止注入权限
 * Mapper、解析角色或调用条件/互斥服务（引擎实现 §3.1 架构约束）。评估口径＝完整评估（先条件、
 * 后权限互斥）、判定面继承开（授父覆盖子）、类型级授权先行放行；clientIp 从当前请求自动装配
 * （无请求上下文时 IP 类条件 fail-closed，沿旧 autoFillEvalContext 语义）。主体必须是权限域投影主体
 * （abstract_user.id）。空输入零引擎调用直接返回。
 * </p>
 */
@Component
public class QueryGate {

    private static final String GATE_KEY = "gate";

    private final DecisionExecutor decisions;

    public QueryGate(DecisionExecutor decisions) {
        this.decisions = decisions;
    }

    /**
     * 按业务编码检查是否有权限（code 传 null 或空白串 = 类型级校验——空白串归一与
     * check/batchCheck 目标编码同口径，2026-09-27 拍板）。
     *
     * @param tenantId         租户ID
     * @param subjectId        权限域投影主体ID（abstract_user.id）
     * @param resourceTypeCode 资源类型码
     * @param resourceCode     业务编码，null/空白 表示类型级校验
     * @param operationCode    操作码
     * @return 是否有权限
     */
    public boolean hasPermissionByCode(Long tenantId, Long subjectId, String resourceTypeCode,
                                        String resourceCode, String operationCode) {
        if (isBlankCode(resourceCode)) {
            return decide(tenantId, subjectId, DecisionTarget.typeLevel(GATE_KEY,
                List.of(operation(resourceTypeCode, operationCode))));
        }
        return decide(tenantId, subjectId, target(new TargetClause(
            operation(resourceTypeCode, operationCode), new ByCode(resourceCode, null, null))));
    }

    /**
     * 按 resource_entity.id 检查是否有权限（仅引擎内部或已完成解析的调用方）。
     * <p>
     * 实例目标直接以 {@code resource_entity.id} 匹配，不做 code 解析；使用边界沿旧口径
     * （资源树、API 映射等 resource_entity 管理链路），USER/ROLE 等业务对象门禁与跨服务
     * SDK 禁止使用（统一业务编码，见 {@link #hasPermissionByCode}）。
     * </p>
     *
     * @param tenantId         租户ID
     * @param subjectId        权限域投影主体ID（abstract_user.id）
     * @param resourceTypeCode 资源类型码
     * @param resourceEntityId resource_entity.id，null 表示类型级校验
     * @param operationCode    操作码
     * @return 是否有权限
     */
    public boolean hasPermissionByEntityId(Long tenantId, Long subjectId, String resourceTypeCode,
                                            Long resourceEntityId, String operationCode) {
        if (resourceEntityId == null) {
            return decide(tenantId, subjectId, DecisionTarget.typeLevel(GATE_KEY,
                List.of(operation(resourceTypeCode, operationCode))));
        }
        return decide(tenantId, subjectId, target(new TargetClause(
            operation(resourceTypeCode, operationCode), new ByEntityId(resourceEntityId))));
    }

    /**
     * 批量获取被拒绝的业务编码集合（纯查询不抛异常）。
     * <p>
     * 每个目标独立判定（PQ-01 修复语义随 T-PERM-095 已为现行行为）；
     * 未知类型/未知操作/未解析到投影实体的编码直接拒绝（fail-closed）；无角色全拒。
     * 输入原键按原序回映射（去重）。
     * </p>
     *
     * @param tenantId         租户ID
     * @param subjectId        权限域投影主体ID（abstract_user.id）
     * @param resourceTypeCode 资源类型码
     * @param resourceCodes    业务编码集合
     * @param operationCode    操作码
     * @return 被拒绝的业务编码集合
     */
    public Set<String> getDeniedResourceCodes(Long tenantId, Long subjectId, String resourceTypeCode,
                                               Set<String> resourceCodes, String operationCode) {
        if (resourceCodes == null || resourceCodes.isEmpty()) {
            return Set.of();
        }
        // 空白码不构造 ByCode（结构校验会整批拒绝）：旧链路空白码解析必落空=直接拒绝（fail-closed），
        // 且单个退化输入不得拖垮同批其他目标（外评 P2，2026-09-27 claude+grok 双通道）
        Set<String> denied = new LinkedHashSet<>();
        List<String> judgable = new ArrayList<>();
        for (String code : new LinkedHashSet<>(resourceCodes)) {
            if (isBlankCode(code)) {
                denied.add(code);
            } else {
                judgable.add(code);
            }
        }
        if (!judgable.isEmpty()) {
            decideAll(tenantId, subjectId, judgable, code -> new TargetClause(
                operation(resourceTypeCode, operationCode), new ByCode(code, null, null)))
                .forEach((code, outcome) -> {
                    if (!outcome.allowed()) {
                        denied.add(code);
                    }
                });
        }
        return denied;
    }

    /**
     * 批量获取被拒绝的 resource_entity.id 集合（纯查询不抛异常，ID 轨）。
     * <p>
     * 按 ID 独立判定后回映射输入 ID（不把 ID 转业务码）；fail-closed 口径同
     * {@link #getDeniedResourceCodes}。
     * </p>
     *
     * @param tenantId         租户ID
     * @param subjectId        权限域投影主体ID（abstract_user.id）
     * @param resourceTypeCode 资源类型码
     * @param resourceEntityIds resource_entity.id 集合
     * @param operationCode    操作码
     * @return 被拒绝的 resource_entity.id 集合
     */
    public Set<Long> getDeniedEntityIds(Long tenantId, Long subjectId, String resourceTypeCode,
                                         Set<Long> resourceEntityIds, String operationCode) {
        if (resourceEntityIds == null || resourceEntityIds.isEmpty()) {
            return Set.of();
        }
        // null 或非正数 ID 不进 ByEntityId（避免拆箱 NPE 或整批结构拒绝）：
        // 与 getDeniedResourceCodes 保持同一单目标 fail-closed 隔离口径，单个退化输入不拖垮整批
        Set<Long> denied = new LinkedHashSet<>();
        List<Long> judgable = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(resourceEntityIds)) {
            if (id == null || id <= 0) {
                denied.add(id);
            } else {
                judgable.add(id);
            }
        }
        if (!judgable.isEmpty()) {
            decideAll(tenantId, subjectId, judgable, id -> new TargetClause(
                operation(resourceTypeCode, operationCode), new ByEntityId(id)))
                .forEach((id, outcome) -> {
                    if (!outcome.allowed()) {
                        denied.add(id);
                    }
                });
        }
        return denied;
    }

    private boolean decide(Long tenantId, Long subjectId, DecisionTarget target) {
        DecisionBatchResult result = decisions.check(request(tenantId, subjectId, List.of(target)));
        return result.outcome(GATE_KEY).allowed();
    }

    /** 独立目标一次批量表达（键=targetKey 字面值，去重后天然唯一）。 */
    private <K> Map<K, DecisionOutcome> decideAll(Long tenantId, Long subjectId, List<K> distinctTargets,
                                                  Function<K, TargetClause> clause) {
        List<DecisionTarget> targets = new ArrayList<>();
        Map<String, K> targetsByKey = new LinkedHashMap<>();
        for (K targetKey : distinctTargets) {
            String key = String.valueOf(targetKey);
            TargetClause clauseOfTarget = clause.apply(targetKey);
            targets.add(DecisionTarget.target(key, clauseOfTarget.operation(), clauseOfTarget.resource(), true));
            targetsByKey.put(key, targetKey);
        }
        DecisionBatchResult result = decisions.check(request(tenantId, subjectId, targets));
        Map<K, DecisionOutcome> byTarget = new LinkedHashMap<>();
        result.outcomes().forEach((key, outcome) -> byTarget.put(targetsByKey.get(key), outcome));
        return byTarget;
    }

    private static DecisionRequest request(Long tenantId, Long subjectId, List<DecisionTarget> targets) {
        return new DecisionRequest(tenantId, new User(subjectId), CallerContext.ofCurrentRequest(), targets);
    }

    private static boolean isBlankCode(String code) {
        return code == null || code.isBlank();
    }

    /** 实例目标：判定面继承开（授父覆盖子），类型级授权先行放行。 */
    private static DecisionTarget target(TargetClause clause) {
        return new DecisionTarget(GATE_KEY, List.of(clause), true, null, false);
    }

    private static TypeOperation operation(String resourceTypeCode, String operationCode) {
        return new TypeOperation(resourceTypeCode, operationCode);
    }
}
