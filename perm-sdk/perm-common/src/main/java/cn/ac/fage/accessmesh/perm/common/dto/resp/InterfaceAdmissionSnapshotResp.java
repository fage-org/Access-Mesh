package cn.ac.fage.accessmesh.perm.common.dto.resp;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 操作准入快照响应体（T-ACCESS-059，契约总册 §25.2 / 设计 §8.4）。
 * <p>
 * 版本化新协议（N22 新旧 schema 命名空间隔离——与旧 {@code InterfaceSnapshotResp}
 * 的 API:ACCESS 放行结构互不复用）。routes[] 携带该服务完整启用路由与各自要求，
 * 不按用户权限裁剪；operationCandidates[] 为最终准入投影（原始 GrantFact 不去重合并，
 * 按 type-operation＋条件身份＋候选类别归并）。本地判定序（网关固定）：
 * 校验模式/版本/时效→完整路由匹配与歧义检测→唯一要求→评该要求条件分支；
 * 存在无条件主授权分支即 MAY_ENTER，否则有候选则回源在线判定，其余拒绝；
 * 带条件分支显式不可本地评估，不变无条件。
 * </p>
 *
 * @param schemaVersion       协议版本（当前 2；1 为 T-ACCESS-175 前旧版；未知版本消费方按配置故障处理）
 * @param tenantId            租户 ID
 * @param subject             被检查主体（可信调用方断言）
 * @param serviceCode         服务编码
 * @param generatedAt         构建时刻
 * @param expiresAt           失效时刻（过期快照不得继续本地判定）
 * @param configGeneration    配置代次（构建期自一致校验；接收侧代次匹配检查）
 * @param routes              完整启用路由与各自准入要求
 * @param operationCandidates 上述要求的候选分支投影
 * @param authorizationStage  恒 OPERATION_ADMISSION
 * @param finalCheckRequired  恒 true（快照不携带绕过业务最终检查的证明）
 */
public record InterfaceAdmissionSnapshotResp(
    int schemaVersion,
    Long tenantId,
    Subject subject,
    String serviceCode,
    LocalDateTime generatedAt,
    LocalDateTime expiresAt,
    long configGeneration,
    List<RouteEntry> routes,
    List<OperationCandidateEntry> operationCandidates,
    String authorizationStage,
    boolean finalCheckRequired
) {

    /** T-ACCESS-175 前的旧版协议号（网关过渡期兼容接收，确保「先网关后 access-service」无停机升级）。 */
    public static final int LEGACY_SCHEMA_VERSION = 1;

    /**
     * 当前协议版本（T-ACCESS-175 提版至 2）：内联条件行与无条件行同为 {@code conditionId=null}，
     * 仅靠 {@code gatewayEvaluable=false} 区分；提版后旧版网关（仅认 version 1）面对新版快照
     * 立刻 fail-closed 返回 503，避免顺序错配或网关回滚时把内联条件误放行。
     */
    public static final int CURRENT_SCHEMA_VERSION = 2;

    /** 被检查主体（网关断言的主体业务键回显）。 */
    public record Subject(String subjectTypeCode, String subjectExternalId) {}

    /**
     * 启用路由条目（method + 路径模式 + 准入要求）。
     */
    public record RouteEntry(String httpMethod, String pathPattern, AdmissionRequirement requiredPermission) {}

    /**
     * 准入候选分支投影。
     * <p>
     * 每个元素承载一个条件身份（无条件用 {@code conditionId=null}）＋一个候选类别
     * （ALL/INSTANCE/CONTEXT_DEFERRED）；仅上下文子行提供的候选保留 CONTEXT_DEFERRED，
     * 不伪装成主授权。条件身份三态：无条件、公共条件（conditionId）、内联条件（授权行自带
     * CEL 表达式，conditionId 同样为 null）。T-ACCESS-175 过渡口径：只有无条件主授权分支
     * gatewayEvaluable=true，带条件分支与 CONTEXT_DEFERRED 分支恒 false，由网关回源在线判定
     * （网关本地 CEL 求值器随 T-ACCESS-176 落地）。
     * </p>
     *
     * @param resourceTypeCode 业务资源类型码
     * @param operationCode    操作码
     * @param conditionId      公共条件 ID；无条件分支与内联条件分支为 null
     * @param gatewayEvaluable 该分支可否本地评估：无条件主授权为 true，带条件分支为 false（需回源，不表示通过）
     * @param candidateKind    候选类别 ALL / INSTANCE / CONTEXT_DEFERRED
     * @param conditionRules   旧 JSON 规则原文字段，过渡期恒 null（字段保留至 T-ACCESS-176 协议改版）
     */
    public record OperationCandidateEntry(
        String resourceTypeCode,
        String operationCode,
        Long conditionId,
        boolean gatewayEvaluable,
        String candidateKind,
        String conditionRules
    ) {}
}
