package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.perm.common.cel.CelConditionException;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionVariables;
import cn.ac.fage.accessmesh.perm.common.cel.CelEvaluationOutcome;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.RouteEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 操作准入快照本地匹配器（T-ACCESS-059 / T-ACCESS-176，契约总册 §25.2 网关本地判定序）。
 * <p>
 * 固定判定序：校验模式/版本/时效 → 完整路由匹配与歧义检测 → 取得唯一要求 → 评该要求的
 * 条件分支。存在通过分支即 MAY_ENTER（ALLOW）；无通过分支但有不可本地评估的候选则回源
 * 在线判定（FALLBACK）；其余拒绝（DENY）。坏条件不会变成无条件分支。
 * </p>
 * <p>
 * 路由匹配从该服务完整启用路由集取全部命中（完整配置优先，N14/N15）：
 * 多匹配同要求去重为一个要求；多匹配异要求为配置故障（CONFIG_FAULT → 终端 503，
 * 不隐式 OR/AND，不挑较弱规则）；无注册匹配拒绝且 ALL 不放行未注册。
 * 模式/版本/时效校验失败同样按配置故障处理（N22：新链失败不回落旧 API:ACCESS）。
 * </p>
 * <p>
 * 条件分支按快照协议版本分流。当前协议（{@code schemaVersion = 3}）严格按显式
 * {@code conditionKind} 分流，不以 {@code conditionId} 是否为空判定无条件：
 * </p>
 * <ul>
 *   <li>{@code UNCONDITIONAL}（非上下文子行）→ 放行；</li>
 *   <li>{@code MANAGED} / {@code INLINE} 带条件文本 → 用与 access-service 同一份共享 CEL 运行时
 *       在本地求值，通过即放行；不带文本（引用主体或资源变量，不可下发）→ 回源；</li>
 *   <li>{@code CONTEXT_DEFERRED}（含候选类别为上下文子行）→ 恒回源，父运行时判定归在线/业务；</li>
 *   <li>{@code conditionKind} 缺失或未知 → 配置故障。</li>
 * </ul>
 * <p>
 * 旧版快照（1、2）没有条件身份字段，按过渡口径识别：{@code conditionId} 为空且
 * {@code gatewayEvaluable=true} 的非上下文子行是无条件分支，其余带条件候选一律回源。
 * </p>
 * 实例线程安全：构造后无状态，共享运行时可并发复用。
 */
@Component
public final class InterfaceAdmissionMatcher {

    private static final Logger log = LoggerFactory.getLogger(InterfaceAdmissionMatcher.class);
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final String KIND_ALL = "ALL";
    private static final String KIND_INSTANCE = "INSTANCE";
    private static final String KIND_CONTEXT_DEFERRED = "CONTEXT_DEFERRED";

    /** 本地判定结果。 */
    public enum Decision {
        /** 存在通过分支（MAY_ENTER）→ 放行业务层做最终检查。 */
        ALLOW,
        /** 无通过分支但有不可本地评估的候选 → 回源 interface-admission 在线判定。 */
        FALLBACK,
        /** 要求明确但无准入资格（正常拒绝，终端 403）。 */
        DENY,
        /** 配置故障（路由歧义/未知 schema 或条件身份/时效或模式校验失败）→ 终端 503，不伪装用户无权限。 */
        CONFIG_FAULT
    }

    /** 候选分支在本地的处置方式。 */
    private enum Disposition {
        /** 无条件主授权，直接放行。 */
        MAIN,
        /** 不可本地评估，回源在线判定。 */
        REMOTE,
        /** 条件文本可下发，本地求值。 */
        LOCAL,
        /** 协议字段缺失或未知，配置故障。 */
        FAULT
    }

    private final CelConditionRuntime conditions;

    /**
     * @param conditions 共享 CEL 条件运行时（与 access-service 同一实现：编译、规范化、求值、cidrMatch）
     */
    public InterfaceAdmissionMatcher(CelConditionRuntime conditions) {
        this.conditions = Objects.requireNonNull(conditions, "conditions");
    }

    /**
     * 本地准入判定。
     *
     * @param snapshot    操作准入快照（null → 不可用 CONFIG_FAULT，由调用方回源/失败关闭）
     * @param serviceCode 路由服务编码（快照主体回显校验用）
     * @param httpMethod  请求 HTTP 方法
     * @param path        请求路径
     * @param clientIp    客户端 IP（网关自身观测的 remoteAddr，作为 CEL 条件 {@code request.ip} 的取值）
     * @param now         判定时钟（UTC；时效校验与时间类条件变量同源）
     * @return ALLOW / FALLBACK / DENY / CONFIG_FAULT
     */
    public Decision match(InterfaceAdmissionSnapshotResp snapshot, String serviceCode,
                          String httpMethod, String path, String clientIp, LocalDateTime now) {
        if (snapshot == null) {
            return Decision.CONFIG_FAULT;
        }
        // —— 判定序①：校验模式/版本/时效 ——
        // 只接受已知版本：当前版 3 与两个兼容接收的旧版（1、2）；只认到 2 的旧网关遇到 3 立刻 CONFIG_FAULT 503
        if (!InterfaceAdmissionSnapshotResp.isKnownSchemaVersion(snapshot.schemaVersion())) {
            log.warn("Admission snapshot schema version unknown: {} (service={})",
                snapshot.schemaVersion(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        if (!"OPERATION_ADMISSION".equals(snapshot.authorizationStage())) {
            log.warn("Admission snapshot authorizationStage unexpected: {} (service={})",
                snapshot.authorizationStage(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        if (snapshot.expiresAt() == null || now == null || !now.isBefore(snapshot.expiresAt())) {
            // 过期快照不得继续本地判定（时效校验；缓存层 TTL 之外的双保险）
            return Decision.CONFIG_FAULT;
        }
        if (!Objects.equals(serviceCode, snapshot.serviceCode())) {
            log.warn("Admission snapshot serviceCode mismatch: {} != {} (route={})",
                snapshot.serviceCode(), serviceCode, serviceCode);
            return Decision.CONFIG_FAULT;
        }
        // 当前协议（schemaVersion >= 3）必须由 access-service 单源提供有效条件时区；旧版 1/2 不做本地条件求值，允许为空
        ZoneId conditionZone = null;
        if (snapshot.schemaVersion() >= InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION) {
            conditionZone = parseConditionTimeZone(snapshot.conditionTimeZone());
            if (conditionZone == null) {
                log.warn("Admission snapshot conditionTimeZone missing or invalid: {} (service={})",
                    snapshot.conditionTimeZone(), serviceCode);
                return Decision.CONFIG_FAULT;
            }
        }

        // —— 判定序②：完整路由匹配与歧义检测（全部命中，不按用户权限挑较弱规则） ——
        List<RouteEntry> routes = snapshot.routes() == null ? List.of() : snapshot.routes();
        Set<AdmissionRequirement> matchedRequirements = new LinkedHashSet<>();
        for (RouteEntry route : routes) {
            if (routeMatches(route, httpMethod, path)) {
                matchedRequirements.add(route.requiredPermission());
            }
        }
        if (matchedRequirements.isEmpty()) {
            // 无注册匹配：拒绝（不能因用户有 ALL 而放行未注册路径）
            return Decision.DENY;
        }
        if (matchedRequirements.size() > 1) {
            // 多匹配异要求：配置故障阻断（20070 等价本地检测，终端 503）
            log.warn("Ambiguous admission requirements for {} {}: {}", httpMethod, path, matchedRequirements);
            return Decision.CONFIG_FAULT;
        }

        // —— 判定序③④：唯一要求 → 评该要求的条件分支 ——
        AdmissionRequirement requirement = matchedRequirements.iterator().next();
        List<OperationCandidateEntry> candidates = snapshot.operationCandidates() == null
            ? List.of() : snapshot.operationCandidates();

        boolean needFallback = false;
        for (OperationCandidateEntry candidate : candidates) {
            if (!requirementMatches(candidate, requirement)) {
                continue;
            }
            if (KIND_CONTEXT_DEFERRED.equals(candidate.candidateKind())) {
                // 仅上下文子行提供的候选：父运行时判定归在线/业务，网关恒不可本地评估
                needFallback = true;
                continue;
            }
            Disposition disposition = disposition(snapshot.schemaVersion(), candidate);
            if (disposition == Disposition.FAULT) {
                log.warn("Admission candidate condition kind unknown: {} (service={}, requirement={})",
                    candidate.conditionKind(), serviceCode, requirement);
                return Decision.CONFIG_FAULT;
            }
            if (disposition == Disposition.MAIN) {
                // 无条件主授权候选 → MAY_ENTER（业务层做最终检查）
                return Decision.ALLOW;
            }
            if (disposition == Disposition.REMOTE) {
                needFallback = true;
                continue;
            }
            switch (evaluate(candidate.conditionExpression(), clientIp, now, conditionZone)) {
                case PASSED -> {
                    return Decision.ALLOW;
                }
                case NOT_EVALUABLE -> needFallback = true;
                case FAILED -> { /* 本分支条件不满足，继续看其他分支 */ }
            }
        }
        return needFallback ? Decision.FALLBACK : Decision.DENY;
    }

    /** 候选分支在本地的处置方式：当前协议按显式条件身份，旧版按过渡口径。 */
    private static Disposition disposition(int schemaVersion, OperationCandidateEntry candidate) {
        if (schemaVersion < InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION) {
            // 旧版快照没有条件身份字段：内联条件的 conditionId 同样为空，无条件分支必须同时看 gatewayEvaluable 与主授权类别
            return candidate.conditionId() == null && candidate.gatewayEvaluable()
                && isMainCandidateKind(candidate.candidateKind())
                ? Disposition.MAIN : Disposition.REMOTE;
        }
        String kind = candidate.conditionKind() == null ? "" : candidate.conditionKind();
        return switch (kind) {
            case OperationCandidateEntry.CONDITION_UNCONDITIONAL -> isMainCandidateKind(candidate.candidateKind())
                ? Disposition.MAIN : Disposition.REMOTE;
            case OperationCandidateEntry.CONDITION_MANAGED, OperationCandidateEntry.CONDITION_INLINE ->
                candidate.conditionExpression() != null && !candidate.conditionExpression().isBlank()
                    ? Disposition.LOCAL : Disposition.REMOTE;
            case OperationCandidateEntry.CONDITION_CONTEXT_DEFERRED -> Disposition.REMOTE;
            default -> Disposition.FAULT;
        };
    }

    private static boolean isMainCandidateKind(String candidateKind) {
        return KIND_ALL.equals(candidateKind) || KIND_INSTANCE.equals(candidateKind);
    }

    /** 解析快照单源下发的部署级条件时区；缺失、空白或非法时区名返回 null（由调用方按 CONFIG_FAULT 处理）。 */
    private static ZoneId parseConditionTimeZone(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        try {
            return ZoneId.of(configured.strip());
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** 本地求值的结论。 */
    private enum Evaluation { PASSED, FAILED, NOT_EVALUABLE }

    /**
     * 用共享 CEL 运行时在本地求值可下发条件：{@code request.ip} 取网关观测的客户端地址，
     * 时间类变量按快照下发的条件时区换算。条件满足即通过；未通过（含变量未绑定、畸形地址、求值异常，
     * 一律按不通过处理）不改变其他分支。条件文本无法编译属不可本地评估，转回源。
     */
    private Evaluation evaluate(String expression, String clientIp, LocalDateTime now, ZoneId conditionZone) {
        final CompiledCelCondition condition;
        try {
            condition = conditions.compile(expression);
        } catch (CelConditionException e) {
            log.warn("Admission candidate condition not compilable at gateway, falling back: {}", e.getMessage());
            return Evaluation.NOT_EVALUABLE;
        }
        Map<String, Object> variables = CelConditionVariables.builder()
            .request(now.toInstant(ZoneOffset.UTC), conditionZone, clientIp)
            .build();
        CelEvaluationOutcome outcome = conditions.evaluate(condition, variables);
        if (outcome.passed()) {
            return Evaluation.PASSED;
        }
        outcome.error().ifPresent(error -> log.debug(
            "Admission candidate condition evaluation failed, treated as not satisfied: {}", error));
        return Evaluation.FAILED;
    }

    private static boolean routeMatches(RouteEntry route, String httpMethod, String path) {
        if (route == null || route.requiredPermission() == null
            || route.httpMethod() == null || route.pathPattern() == null
            || !route.httpMethod().equalsIgnoreCase(httpMethod)) {
            return false;
        }
        return route.pathPattern().equals(path) || PATH_MATCHER.match(route.pathPattern(), path);
    }

    private static boolean requirementMatches(OperationCandidateEntry candidate, AdmissionRequirement requirement) {
        return candidate != null && requirement != null
            && Objects.equals(candidate.resourceTypeCode(), requirement.resourceTypeCode())
            && Objects.equals(candidate.operationCode(), requirement.operationCode());
    }
}
