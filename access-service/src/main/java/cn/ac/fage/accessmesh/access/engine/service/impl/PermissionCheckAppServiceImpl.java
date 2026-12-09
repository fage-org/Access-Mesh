package cn.ac.fage.accessmesh.access.engine.service.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import cn.ac.fage.accessmesh.perm.common.dto.req.AuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.BatchAuthCheckReq;
import cn.ac.fage.accessmesh.access.engine.dto.AuthCheckResp;
import cn.ac.fage.accessmesh.access.engine.dto.BatchAuthCheckResp;
import cn.ac.fage.accessmesh.access.engine.dto.BatchAuthCheckResp.AuthCheckItemResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionBatchResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionRequest;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionTarget;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.service.PermissionCheckAppService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.util.PermResultUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


/**
 * 权限检查应用服务实现
 * <p>
 * 提供纯校验功能：单次校验、批量校验。
 * check/batchCheck 全部表达为判定请求交给判定执行器；外层职责保留——主体业务键解析、
 * USER_NOT_FOUND 缺省、原序/重复项（按下标作目标键）、请求级父上下文与请求级单一评估时刻
 * （一次请求一个运行态）。
 * </p>
 */
@Service
public class PermissionCheckAppServiceImpl implements PermissionCheckAppService {


    private static final String CHECK_KEY = "check";

    private final TypeResolutionService typeResolutionService;
    private final DecisionExecutor decisions;

    /**
     * 构造函数注入依赖
     *
     * @param typeResolutionService 类型解析服务
     * @param decisions              判定执行器（check/batchCheck）
     */
    public PermissionCheckAppServiceImpl(TypeResolutionService typeResolutionService,
                                         DecisionExecutor decisions) {
        this.typeResolutionService = typeResolutionService;
        this.decisions = decisions;
    }

    /**
     * 单次权限校验
     * <p>
     * 校验指定用户对某资源的某操作是否有权限。
     * 无编码目标（含空白串归一，2026-09-27 用户拍板）= 类型级目标；有编码目标 =
     * 单子句实例目标，判定面继承按 inheritMode 显式开（PARENT/BOTH）。
     * context.clientIp 提取为受信 IP（SDK 契约）；顶层 evaluatedAt/timestamp 键
     * 不再静默处理——CallerContext 结构拒绝（400 VALIDATION_FAILED，2026-09-27 外评处置修订）。
     * </p>
     *
     * @param tenantId 租户ID
     * @param req      校验请求，包含用户标识、资源类型、资源编码、操作码等
     * @return 校验响应，包含是否允许、拒绝原因、命中结果记录与条件评估状态（T-API-003：matched id 字段族恢复回传）
     */
    @Override
    @Transactional(readOnly = true)
    public AuthCheckResp check(Long tenantId, AuthCheckReq req) {
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) return AuthCheckResp.deny("USER_NOT_FOUND", false);

        DecisionTarget target = target(CHECK_KEY, req.resourceTypeCode(), req.resourceCode(), req.operationCode(),
            req.codeType(), req.domainCode(), inheritClosureOf(req.inheritMode()),
            parentRequirement(req.parentResourceTypeCode(), req.parentResourceCode(),
                req.parentCodeType(), req.parentOperationCodes()));
        DecisionBatchResult result = decisions.check(new DecisionRequest(tenantId, new User(userId),
            callerContext(req.context()), List.of(target)));
        return PermResultUtils.toAuthCheckResp(result.outcome(CHECK_KEY));
    }

    /**
     * 批量权限校验
     * <p>
     * 多个独立目标一次判定请求批量表达（禁循环 N 次调用）：目标键=输入下标（原序/重复项天然对齐）；
     * 请求级单一评估时刻由引擎运行态承担（旧 a2 定案的钉住语义等价）；请求级父上下文＝同值
     * ParentRequirement 挂全批目标（同值父要求在一次执行内只判定一次）。
     * </p>
     *
     * @param tenantId 租户ID
     * @param req      批量校验请求，包含用户标识和校验项列表
     * @return 批量校验响应，包含每项的校验结果列表
     */
    @Override
    @Transactional(readOnly = true)
    public BatchAuthCheckResp batchCheck(Long tenantId, BatchAuthCheckReq req) {
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) {
            return new BatchAuthCheckResp(req.items().stream()
                .map(item -> new AuthCheckItemResult(
                    item.resourceTypeCode(), item.resourceCode(), item.operationCode(), false, "USER_NOT_FOUND",
                    List.of(), List.of(), false))
                .toList());
        }
        CallerContext caller = callerContext(req.context());
        ParentRequirement parent = parentRequirement(req.parentResourceTypeCode(), req.parentResourceCode(),
            req.parentCodeType(), req.parentOperationCodes());
        List<DecisionTarget> targets = new ArrayList<>(req.items().size());
        for (int i = 0; i < req.items().size(); i++) {
            BatchAuthCheckReq.AuthCheckItem item = req.items().get(i);
            targets.add(target(String.valueOf(i), item.resourceTypeCode(), item.resourceCode(),
                item.operationCode(), item.codeType(), item.domainCode(),
                inheritClosureOf(item.inheritMode()), parent));
        }
        DecisionBatchResult result = decisions.check(new DecisionRequest(tenantId, new User(userId), caller, targets));
        List<AuthCheckItemResult> results = new ArrayList<>(req.items().size());
        for (int i = 0; i < req.items().size(); i++) {
            BatchAuthCheckReq.AuthCheckItem item = req.items().get(i);
            AuthCheckResp projected = PermResultUtils.toAuthCheckResp(result.outcome(String.valueOf(i)));
            results.add(new AuthCheckItemResult(
                item.resourceTypeCode(), item.resourceCode(), item.operationCode(),
                projected.allowed(), projected.reason(), projected.matchedRoleIds(),
                projected.matchedPermissionIds(), projected.conditionEvaluated()));
        }
        return new BatchAuthCheckResp(List.copyOf(results));
    }

    /**
     * {@code inheritMode} SDK 线格式参数解析（check 族契约口径，T-PERM-092 收编）：
     * "PARENT"/"BOTH" → 判定面继承开；"CHILD"/"NONE"/其他含缺省 → 关。
     *
     * @param inheritMode 继承模式（可 null）
     * @return 判定面继承开关
     */
    private static boolean inheritClosureOf(String inheritMode) {
        return "PARENT".equalsIgnoreCase(inheritMode) || "BOTH".equalsIgnoreCase(inheritMode);
    }

    /**
     * 判定目标两档：无编码目标（含空白串归一类型级目标，2026-09-27 拍板）或单子句实例目标
     * （类型级授权先行放行；判定面继承按 inheritClosure 开关）。
     */
    private static DecisionTarget target(String key, String resourceTypeCode, String resourceCode,
                                         String operationCode, String codeType, String domainCode,
                                         boolean inheritClosure, ParentRequirement parent) {
        TypeOperation operation = new TypeOperation(resourceTypeCode, operationCode);
        if (resourceCode == null || resourceCode.isBlank()) {
            return DecisionTarget.typeLevel(key, List.of(operation));
        }
        TargetClause clause = new TargetClause(operation, new ByCode(resourceCode, codeType, domainCode));
        return new DecisionTarget(key, List.of(clause), inheritClosure, parent, false);
    }

    /**
     * 主资源上下文构造（null 元素防御过滤——SDK 请求经 JSON 反序列化可含 null 值）。
     * 退化输入归一（外评 P2，2026-09-27 claude+grok 双通道，与空白目标编码拍板同口径）：
     * 父类型/父编码任一为空白串时按无父处理（旧链路空白父编码解析必落空=父判定不命中、
     * 主行照常判定；depend_on 子行 fail-closed），避免新引擎 ByCode 空白码触发结构拒绝（400）；
     * 父操作集过滤后空集＝父判定必不命中，语义等价于无父，同归一。
     */
    private static ParentRequirement parentRequirement(String parentResourceTypeCode, String parentResourceCode,
                                                        String parentCodeType, List<String> operationCodes) {
        if (parentResourceTypeCode == null || parentResourceTypeCode.isBlank()
            || parentResourceCode == null || parentResourceCode.isBlank()) {
            return null;
        }
        Set<String> filtered = operationCodes == null ? Set.of()
            : Set.copyOf(operationCodes.stream().filter(Objects::nonNull).toList());
        if (filtered.isEmpty()) {
            return null;
        }
        return new ParentRequirement(parentResourceTypeCode,
            new ByCode(parentResourceCode, parentCodeType, null), filtered);
    }

    /** SDK 契约 {@code context.clientIp} 键提取为受信 IP，其余键归调用方属性；
     *  顶层 evaluatedAt/timestamp 键由 CallerContext 结构拒绝（400 VALIDATION_FAILED，
     *  2026-09-27 外评处置修订；T-PERM-090 起统一走 {@link CallerContext#fromCallerMap} 公共工厂）。 */
    private static CallerContext callerContext(Map<String, Object> context) {
        return CallerContext.fromCallerMap(context);
    }
}
