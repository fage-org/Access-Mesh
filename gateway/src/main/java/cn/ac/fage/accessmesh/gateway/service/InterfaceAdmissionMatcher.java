package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.RouteEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.AntPathMatcher;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 操作准入快照本地匹配器（T-ACCESS-059，契约总册 §25.2 网关本地判定序）。
 * <p>
 * 固定判定序：校验模式/版本/时效 → 完整路由匹配与歧义检测 → 取得唯一要求 → 评该要求的
 * 条件分支。存在无条件（非 CONTEXT_DEFERRED）分支即 MAY_ENTER（ALLOW）；无通过分支但有
 * 需远端求值候选则回源在线判定（FALLBACK）；其余拒绝（DENY）。坏条件显式不可用
 * （内联缺失/解析失败＝不可用分支，不转为无条件）。
 * </p>
 * <p>
 * 路由匹配从该服务完整启用路由集取全部命中（完整配置优先，N14/N15）：
 * 多匹配同要求去重为一个要求；多匹配异要求为配置故障（CONFIG_FAULT → 终端 503，
 * 不隐式 OR/AND，不挑较弱规则）；无注册匹配拒绝且 ALL 不放行未注册。
 * 模式/版本/时效校验失败同样按配置故障/不可用处理（N22：新链失败不回落旧 API:ACCESS）。
 * </p>
 * <p>
 * 条件分支（T-ACCESS-175 过渡口径）：无条件分支的识别是「conditionId 为空 且
 * gatewayEvaluable=true 且非 CONTEXT_DEFERRED」——内联条件的 conditionId 同样为空，
 * 不得再以 conditionId 判定无条件放行。带条件分支（公共条件/内联条件/CONTEXT_DEFERRED）
 * 一律回源在线判定，由 access-service 用共享 CEL 运行时求值；网关本地 CEL 求值器与显式
 * conditionKind 协议随 T-ACCESS-176 落地。
 * </p>
 */
public final class InterfaceAdmissionMatcher {

    private static final Logger log = LoggerFactory.getLogger(InterfaceAdmissionMatcher.class);
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final String KIND_CONTEXT_DEFERRED = "CONTEXT_DEFERRED";

    /** 本地判定结果。 */
    public enum Decision {
        /** 存在无条件分支（MAY_ENTER）→ 放行业务层做最终检查。 */
        ALLOW,
        /** 无通过分支但有需远端求值候选 → 回源 interface-admission 在线判定。 */
        FALLBACK,
        /** 要求明确但无准入资格（正常拒绝，终端 403）。 */
        DENY,
        /** 配置故障（路由歧义/未知 schema/时效或模式校验失败）→ 终端 503，不伪装用户无权限。 */
        CONFIG_FAULT
    }

    private InterfaceAdmissionMatcher() {}

    /**
     * 本地准入判定。
     *
     * @param snapshot    操作准入快照（null → 不可用 CONFIG_FAULT，由调用方回源/失败关闭）
     * @param serviceCode 路由服务编码（快照主体回显校验用）
     * @param httpMethod  请求 HTTP 方法
     * @param path        请求路径
     * @param clientIp    客户端 IP（保留给 T-ACCESS-176 网关 CEL 求值；当前带条件分支一律回源）
     * @param now         判定时钟（时效校验与将来的时间条件评估同源）
     * @return ALLOW / FALLBACK / DENY / CONFIG_FAULT
     */
    public static Decision match(InterfaceAdmissionSnapshotResp snapshot, String serviceCode,
                                 String httpMethod, String path, String clientIp, LocalDateTime now) {
        if (snapshot == null) {
            return Decision.CONFIG_FAULT;
        }
        // —— 判定序①：校验模式/版本/时效 ——
        // 接受 CURRENT_SCHEMA_VERSION(2) 与 LEGACY_SCHEMA_VERSION(1)（保证「先网关后 access-service」
        // 平滑升级；旧网关仅认 1，遇到新版 2 立刻 CONFIG_FAULT 503 防止内联条件被误放行）
        if (snapshot.schemaVersion() != InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION
            && snapshot.schemaVersion() != InterfaceAdmissionSnapshotResp.LEGACY_SCHEMA_VERSION) {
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
            if (isUnconditional(candidate)) {
                // 无条件主授权候选 → MAY_ENTER（业务层做最终检查）
                return Decision.ALLOW;
            }
            // 带条件分支（公共条件/内联条件）或 CONTEXT_DEFERRED：网关不本地求值，回源在线判定
            // （契约 §25.2：内联缺失或不可本地评估不转为无条件）
            needFallback = true;
        }
        return needFallback ? Decision.FALLBACK : Decision.DENY;
    }

    /**
     * 无条件分支判定：conditionId 为空、gatewayEvaluable=true 且非 CONTEXT_DEFERRED。
     * <p>
     * 三者缺一不可：内联条件的 conditionId 为空但 gatewayEvaluable=false；CONTEXT_DEFERRED 分支
     * 恒不可本地评估（父运行时判定归业务/在线）。只看 conditionId 会把内联条件误判为无条件。
     * </p>
     */
    private static boolean isUnconditional(OperationCandidateEntry candidate) {
        return candidate.conditionId() == null
            && candidate.gatewayEvaluable()
            && !KIND_CONTEXT_DEFERRED.equals(candidate.candidateKind());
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
