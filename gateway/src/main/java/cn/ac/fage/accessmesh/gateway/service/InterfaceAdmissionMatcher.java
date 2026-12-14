package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.perm.common.admission.AdmissionRouteTable;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionException;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionVariables;
import cn.ac.fage.accessmesh.perm.common.cel.CelEvaluationOutcome;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.gateway.cache.AdmissionRoutesSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 操作准入本地匹配器（T-ACCESS-059 / T-ACCESS-176 / T-ACCESS-181，契约总册 §25.2 网关本地判定序）。
 * <p>
 * 输入是两层快照：服务路由表（{@link AdmissionRoutesSnapshot}，与主体无关、缓存命中后带预编译路由表）与
 * 用户准入候选（{@link InterfaceAdmissionCandidatesResp}）。固定判定序：逐层校验版本/时效/归属（租户与服务，
 * 候选层另核主体） → 路由表取全部命中并做歧义检测 → 取得唯一要求 → 评该要求的条件分支。存在通过分支即
 * MAY_ENTER（ALLOW）；无通过分支但有不可本地评估的候选则回源在线判定（FALLBACK）；其余拒绝（DENY）。
 * 坏条件不会变成无条件分支。
 * </p>
 * <p>
 * 路由匹配从该服务完整启用路由集取全部命中（完整配置优先，N14/N15）：多匹配同要求去重为一个要求；
 * 多匹配异要求为配置故障（CONFIG_FAULT → 终端 503，不隐式 OR/AND，不挑较弱规则）；无注册匹配拒绝
 * 且 ALL 不放行未注册。匹配经 {@link AdmissionRouteTable}——与 access-service 在线判定是同一份实现，
 * 输入必须是共享 {@code normalizedPath} 的结果：矩阵参数、重复斜杠、尾斜杠与非保留字符编码的写法
 * 得到与规范写法相同的命中集合，精确路由不会被 {@code /reports/export;x=1} 这类写法绕开。
 * </p>
 * <p>
 * 协议（{@code schemaVersion = 4}，两层同版本）严格按显式 {@code conditionKind} 分流，不以
 * {@code conditionId} 是否为空判定无条件：
 * </p>
 * <ul>
 *   <li>{@code UNCONDITIONAL}（非上下文子行）→ 放行；</li>
 *   <li>{@code MANAGED} / {@code INLINE} 带条件文本 → 用与 access-service 同一份共享 CEL 运行时
 *       在本地求值，通过即放行；不带文本（引用主体或资源变量，不可下发）→ 回源；</li>
 *   <li>{@code CONTEXT_DEFERRED}（含候选类别为上下文子行）→ 恒回源，父运行时判定归在线/业务；</li>
 *   <li>{@code conditionKind} 缺失或未知 → 配置故障。</li>
 * </ul>
 * 实例线程安全：构造后无状态，共享运行时可并发复用。
 */
@Component
public final class InterfaceAdmissionMatcher {

    private static final Logger log = LoggerFactory.getLogger(InterfaceAdmissionMatcher.class);

    private static final String AUTHORIZATION_STAGE = "OPERATION_ADMISSION";
    private static final String KIND_ALL = "ALL";
    private static final String KIND_INSTANCE = "INSTANCE";
    private static final String KIND_CONTEXT_DEFERRED = "CONTEXT_DEFERRED";

    /** 本地判定结果。 */
    public enum Decision {
        /** 存在通过分支（MAY_ENTER）→ 放行业务层做最终检查。 */
        ALLOW,
        /** 无通过分支但有不可本地评估的候选 → 回源 interface-admission 在线判定。 */
        FALLBACK,
        /** 要求明确但无准入资格，或无注册匹配（正常拒绝，终端 403）。 */
        DENY,
        /** 配置故障（路由歧义/未知 schema 或条件身份/时效校验失败）→ 终端 503，不伪装用户无权限。 */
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

    /** 本地求值的结论。 */
    private enum Evaluation { PASSED, FAILED, NOT_EVALUABLE }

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
     * @param routes             服务路由表快照（含预编译路由表；null → CONFIG_FAULT）
     * @param candidates         该主体的候选快照（null → CONFIG_FAULT）
     * @param tenantId           请求租户 ID（两层快照的租户回显校验用）
     * @param subjectTypeCode    请求主体的类型编码（候选快照的主体回显校验用）
     * @param subjectExternalId  请求主体的外部标识（同上）
     * @param serviceCode        路由服务编码（两层快照的服务回显校验用）
     * @param httpMethod         请求 HTTP 方法
     * @param normalizedPath     共享规范化后的请求路径
     * @param clientIp           客户端 IP（网关自身观测的 remoteAddr，作为 CEL 条件 {@code request.ip} 的取值）
     * @param now                判定时钟（UTC；时效校验与时间类条件变量同源）
     * @return ALLOW / FALLBACK / DENY / CONFIG_FAULT
     */
    public Decision match(AdmissionRoutesSnapshot routes, InterfaceAdmissionCandidatesResp candidates,
                          Long tenantId, String subjectTypeCode, String subjectExternalId, String serviceCode,
                          String httpMethod, String normalizedPath, String clientIp, LocalDateTime now) {
        // —— 判定序①：逐层校验版本/时效 ——
        // 只接受已知版本（当前版 4）：两层各自校验，任一层不合规即配置故障（新链失败不回落旧链）
        if (routes == null || routes.source() == null || routes.table() == null) {
            return Decision.CONFIG_FAULT;
        }
        InterfaceAdmissionRoutesResp routeSnapshot = routes.source();
        if (!InterfaceAdmissionRoutesResp.isKnownSchemaVersion(routeSnapshot.schemaVersion())) {
            log.warn("Admission routes schema version unknown: {} (service={})",
                routeSnapshot.schemaVersion(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        if (!AUTHORIZATION_STAGE.equals(routeSnapshot.authorizationStage())) {
            log.warn("Admission routes authorizationStage unexpected: {} (service={})",
                routeSnapshot.authorizationStage(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        // 过期快照不得继续本地判定（时效校验；缓存层 TTL 之外的双保险）
        if (!isFresh(routeSnapshot.expiresAt(), now)) {
            return Decision.CONFIG_FAULT;
        }
        // 两层各自缓存：路由表必须属于当前请求的租户与服务，键串档不得被当成本租户的路由表
        if (!Objects.equals(tenantId, routeSnapshot.tenantId())) {
            log.warn("Admission routes tenantId mismatch: snapshot={} requested={}",
                routeSnapshot.tenantId(), tenantId);
            return Decision.CONFIG_FAULT;
        }
        if (!Objects.equals(serviceCode, routeSnapshot.serviceCode())) {
            log.warn("Admission routes serviceCode mismatch: snapshot={} requested={}",
                routeSnapshot.serviceCode(), serviceCode);
            return Decision.CONFIG_FAULT;
        }

        if (candidates == null) {
            return Decision.CONFIG_FAULT;
        }
        if (!InterfaceAdmissionCandidatesResp.isKnownSchemaVersion(candidates.schemaVersion())) {
            log.warn("Admission candidates schema version unknown: {} (service={})",
                candidates.schemaVersion(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        if (!AUTHORIZATION_STAGE.equals(candidates.authorizationStage())) {
            log.warn("Admission candidates authorizationStage unexpected: {} (service={})",
                candidates.authorizationStage(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        if (!isFresh(candidates.expiresAt(), now)) {
            return Decision.CONFIG_FAULT;
        }
        if (!Objects.equals(tenantId, candidates.tenantId())) {
            log.warn("Admission candidates tenantId mismatch: snapshot={} requested={}",
                candidates.tenantId(), tenantId);
            return Decision.CONFIG_FAULT;
        }
        if (!Objects.equals(serviceCode, candidates.serviceCode())) {
            log.warn("Admission candidates serviceCode mismatch: snapshot={} requested={}",
                candidates.serviceCode(), serviceCode);
            return Decision.CONFIG_FAULT;
        }
        // 两层各自缓存：候选层必须属于当前请求的主体，键串档不得被当成该用户的候选
        if (candidates.subject() == null
            || !Objects.equals(subjectTypeCode, candidates.subject().subjectTypeCode())
            || !Objects.equals(subjectExternalId, candidates.subject().subjectExternalId())) {
            log.warn("Admission candidates subject mismatch (service={}, requested={}:{})",
                serviceCode, subjectTypeCode, subjectExternalId);
            return Decision.CONFIG_FAULT;
        }
        // 当前协议必须由 access-service 单源提供有效条件时区
        ZoneId conditionZone = parseConditionTimeZone(candidates.conditionTimeZone());
        if (conditionZone == null) {
            log.warn("Admission candidates conditionTimeZone missing or invalid: {} (service={})",
                candidates.conditionTimeZone(), serviceCode);
            return Decision.CONFIG_FAULT;
        }

        // —— 判定序②：路由表取全部命中与歧义检测（不按用户权限挑较弱规则） ——
        Set<AdmissionRequirement> matchedRequirements = routes.table().match(httpMethod, normalizedPath);
        if (matchedRequirements.isEmpty()) {
            // 无注册匹配：拒绝（不能因用户有 ALL 而放行未注册路径）
            return Decision.DENY;
        }
        if (matchedRequirements.size() > 1) {
            // 多匹配异要求：配置故障阻断（20070 等价本地检测，终端 503）
            log.warn("Ambiguous admission requirements for {} {}: {}", httpMethod, normalizedPath, matchedRequirements);
            return Decision.CONFIG_FAULT;
        }

        // —— 判定序③④：唯一要求 → 评该要求的条件分支 ——
        AdmissionRequirement requirement = matchedRequirements.iterator().next();
        List<OperationCandidateEntry> entries = candidates.operationCandidates() == null
            ? List.of() : candidates.operationCandidates();

        boolean needFallback = false;
        for (OperationCandidateEntry candidate : entries) {
            if (!requirementMatches(candidate, requirement)) {
                continue;
            }
            Disposition disposition = disposition(candidate);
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

    private static boolean isFresh(LocalDateTime expiresAt, LocalDateTime now) {
        return expiresAt != null && now != null && now.isBefore(expiresAt);
    }

    /** 候选分支在本地的处置方式：按显式条件身份分流。 */
    private static Disposition disposition(OperationCandidateEntry candidate) {
        if (KIND_CONTEXT_DEFERRED.equals(candidate.candidateKind())) {
            // 仅上下文子行提供的候选：父运行时判定归在线/业务，网关恒不可本地评估
            return Disposition.REMOTE;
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

    private static boolean requirementMatches(OperationCandidateEntry candidate, AdmissionRequirement requirement) {
        return candidate != null && requirement != null
            && Objects.equals(candidate.resourceTypeCode(), requirement.resourceTypeCode())
            && Objects.equals(candidate.operationCode(), requirement.operationCode());
    }
}
