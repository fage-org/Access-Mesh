package cn.ac.fage.accessmesh.perm.common.dto.resp;

import cn.ac.fage.accessmesh.perm.common.admission.AdmissionSnapshotSchema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 操作准入候选快照（T-ACCESS-181，契约总册 §25.2）。
 * <p>
 * 准入快照两层之一：该主体在该服务命中的候选分支投影，按
 * {@code (tenantId, subjectTypeCode, userId, serviceCode)} 缓存。候选按「类型-操作＋条件身份＋候选类别」
 * 归并，每个候选以显式 {@code conditionKind} 携带条件身份，快照顶层单源携带部署级条件时区
 * {@code conditionTimeZone}。另一层是 {@link InterfaceAdmissionRoutesResp}（服务路由表与准入要求）。
 * </p>
 * <p>
 * 网关固定判定序：先由路由表取得唯一要求，再评该要求的候选分支——存在无条件主授权分支即 MAY_ENTER，
 * 可下发的条件分支由网关本地求值，不可本地评估的分支回源在线判定，其余拒绝；带条件分支不变无条件。
 * </p>
 *
 * @param schemaVersion       协议版本（当前 4；未知版本消费方按配置故障处理）
 * @param tenantId            租户 ID
 * @param subject             被检查主体（可信调用方断言的回显）
 * @param serviceCode         服务编码
 * @param generatedAt         构建时刻
 * @param expiresAt           失效时刻（过期快照不得继续本地判定）
 * @param operationCandidates 候选分支投影；主体未知或服务未登记、停用时为空列表
 * @param authorizationStage  恒 OPERATION_ADMISSION
 * @param finalCheckRequired  恒 true（快照不携带绕过业务最终检查的证明）
 * @param conditionTimeZone   部署级条件时区（IANA 时区 ID，由 access-service 单源下发，网关本地求值时间类变量用）
 */
public record InterfaceAdmissionCandidatesResp(
    int schemaVersion,
    Long tenantId,
    Subject subject,
    String serviceCode,
    LocalDateTime generatedAt,
    LocalDateTime expiresAt,
    List<OperationCandidateEntry> operationCandidates,
    String authorizationStage,
    boolean finalCheckRequired,
    String conditionTimeZone
) {

    /** 当前协议版本（两层快照消息同值）。 */
    public static final int CURRENT_SCHEMA_VERSION = AdmissionSnapshotSchema.CURRENT_SCHEMA_VERSION;

    /** 消费方能否识别该版本；其余按配置故障处理。 */
    public static boolean isKnownSchemaVersion(int schemaVersion) {
        return AdmissionSnapshotSchema.isKnown(schemaVersion);
    }

    /** 被检查主体（网关断言的主体业务键回显）。 */
    public record Subject(String subjectTypeCode, String subjectExternalId) {}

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
