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
 * 存在无条件主授权分支即 MAY_ENTER，可下发的条件分支由网关本地求值，不可本地评估的
 * 分支回源在线判定，其余拒绝；带条件分支不变无条件。
 * </p>
 *
 * @param schemaVersion       协议版本（当前 3；2 为 T-ACCESS-175 过渡期、1 为其之前的旧版；未知版本消费方按配置故障处理）
 * @param tenantId            租户 ID
 * @param subject             被检查主体（可信调用方断言）
 * @param serviceCode         服务编码
 * @param generatedAt         构建时刻
 * @param expiresAt           失效时刻（过期快照不得继续本地判定）
 * @param configGeneration    配置代次（构建期自一致校验；接收侧不消费）
 * @param routes              完整启用路由与各自准入要求
 * @param operationCandidates 上述要求的候选分支投影
 * @param authorizationStage  恒 OPERATION_ADMISSION
 * @param finalCheckRequired  恒 true（快照不携带绕过业务最终检查的证明）
 * @param conditionTimeZone   部署级条件时区（IANA 时区 ID，由 access-service 单源下发，网关本地求值时间类变量用；旧版 1/2 快照可空）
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
    boolean finalCheckRequired,
    String conditionTimeZone
) {

    /** T-ACCESS-175 前的旧版协议号（网关兼容接收，确保「先网关后 access-service」无停机升级）。 */
    public static final int LEGACY_SCHEMA_VERSION = 1;

    /**
     * T-ACCESS-175 过渡期协议号：内联条件行与无条件行同为 {@code conditionId=null}，仅靠
     * {@code gatewayEvaluable=false} 区分，不带条件身份字段。提版后旧版网关（仅认 version 1）
     * 面对过渡期快照立刻 fail-closed 返回 503，避免顺序错配或网关回滚时把内联条件误放行。
     */
    public static final int TRANSITIONAL_SCHEMA_VERSION = 2;

    /**
     * 当前协议版本（T-ACCESS-176 提版至 3）：候选携带显式条件身份
     * （{@code conditionKind}/{@code conditionExpression}），快照顶层单源携带
     * {@code conditionTimeZone}，网关按条件身份分流并本地求值可下发条件。只认到 2 的网关面对 3 立刻 fail-closed 返回 503。
     */
    public static final int CURRENT_SCHEMA_VERSION = 3;

    /** 网关能识别的协议版本：当前版与两个兼容接收的旧版；其余按配置故障处理。 */
    public static boolean isKnownSchemaVersion(int schemaVersion) {
        return schemaVersion == CURRENT_SCHEMA_VERSION
            || schemaVersion == TRANSITIONAL_SCHEMA_VERSION
            || schemaVersion == LEGACY_SCHEMA_VERSION;
    }

    /** 被检查主体（网关断言的主体业务键回显）。 */
    public record Subject(String subjectTypeCode, String subjectExternalId) {}

    /**
     * 启用路由条目（method + 路径模式 + 准入要求）。
     */
    public record RouteEntry(String httpMethod, String pathPattern, AdmissionRequirement requiredPermission) {}

    /**
     * 准入候选分支投影。
     * <p>
     * 每个元素承载一个条件身份（{@code conditionKind}）＋一个候选类别
     * （ALL/INSTANCE/CONTEXT_DEFERRED）；仅上下文子行提供的候选保留 CONTEXT_DEFERRED，
     * 不伪装成主授权。条件身份四态：无条件、公共条件（{@code conditionId}）、内联条件
     * （授权行自带 CEL 表达式；可下发按规范化文本去重，不可下发同要求同类别合并为一条回源占位）、
     * 上下文子行。公共条件或内联条件存在时不得输出 {@code UNCONDITIONAL}。网关只按 {@code conditionKind}
     * 分流，不以 {@code conditionId} 是否为空判定无条件。
     * </p>
     *
     * @param resourceTypeCode    业务资源类型码
     * @param operationCode       操作码
     * @param conditionId         公共条件 ID（仅 {@code MANAGED} 分支非空）
     * @param gatewayEvaluable    该分支可否本地评估：{@code conditionExpression} 非空、网关可直接求值时为 true；
     *                            为 false 表示需回源，不表示通过
     * @param candidateKind       候选类别 ALL / INSTANCE / CONTEXT_DEFERRED
     * @param conditionKind       条件身份 UNCONDITIONAL / MANAGED / INLINE / CONTEXT_DEFERRED
     * @param conditionExpression 条件的 CEL 文本（规范化形态）；不可下发（引用主体或资源变量）时为 null
     */
    public record OperationCandidateEntry(
        String resourceTypeCode,
        String operationCode,
        Long conditionId,
        boolean gatewayEvaluable,
        String candidateKind,
        String conditionKind,
        String conditionExpression
    ) {
        /** 无条件主授权分支：网关直接 MAY_ENTER（业务层做最终检查）。 */
        public static final String CONDITION_UNCONDITIONAL = "UNCONDITIONAL";
        /** 公共条件分支：表达式取自公共条件模板，{@code conditionId} 非空。 */
        public static final String CONDITION_MANAGED = "MANAGED";
        /** 授权行内联条件分支：表达式来自授权行，{@code conditionId} 为空。 */
        public static final String CONDITION_INLINE = "INLINE";
        /** 上下文子行分支：父运行时判定归在线/业务，网关恒不可本地评估。 */
        public static final String CONDITION_CONTEXT_DEFERRED = "CONTEXT_DEFERRED";
    }
}
