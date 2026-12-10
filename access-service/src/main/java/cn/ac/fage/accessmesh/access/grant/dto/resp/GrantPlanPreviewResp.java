package cn.ac.fage.accessmesh.access.grant.dto.resp;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 授撤影响预览响应（T-PERM-073，契约 §11.4.1；T-ACCESS-174 增补生效集合段）。
 *
 * <p>预览仅供参考（advisory 恒 true）：基于当前种子得到 beforeDesired、计划假想状态得到
 * afterDesired，added/removed/retained 是计划导致的变化；现有漂移由 driftDetected 表示，
 * 不计入计划影响。保存按服务端事务内最新事实重算，不要求与预览一致。</p>
 *
 * <p>生效集合段（T-ACCESS-174）：{@code effective} 返回草稿应用后角色的最终有效操作集合
 * （显式行 × 操作蕴含闭包 × 资源树继承 × AUTO_DEP 推导投影），按单元格聚合结构化来源链，
 * 由后端依据最新事实与 {@code OperationCatalog} 单一权威计算；同受 maxItems 展示预算保护
 * （effectiveTruncated=true 时矩阵视图不完整，不能宣称全量）。</p>
 *
 * @param advisory        恒 true（仅供参考，不构成保存凭证）
 * @param viewedAt        一致视图读取时间
 * @param removed         计划导致回收的自动事实（无其他显式来源支持）
 * @param added           计划导致新增的自动事实
 * @param retained        受本计划影响但仍有其他显式来源支持的自动事实
 * @param removedTotal    removed 组完整数量（maxItems 只截断展示，分组数字以本字段为准）
 * @param addedTotal      added 组完整数量
 * @param retainedTotal   retained 组完整数量
 * @param totalCount      三组完整数量之和（maxItems 只截断展示）
 * @param truncated       影响组输出数小于 totalCount 时 true——空数组不能独立解释为无影响
 * @param driftDetected   现有 desired 与 actual AUTO_DEP 已有漂移（非计划导致）
 * @param effective       草稿应用后的生效单元格（目标资源 × 操作码 × 来源链；maxItems 截断展示）
 * @param effectiveTotal  生效单元格完整数量（矩阵计数以本字段为准）
 * @param effectiveTruncated 生效集合输出数小于 effectiveTotal 时 true——矩阵视图不完整
 */
public record GrantPlanPreviewResp(
    boolean advisory,
    LocalDateTime viewedAt,
    List<FactElement> removed,
    List<FactElement> added,
    List<FactElement> retained,
    long removedTotal,
    long addedTotal,
    long retainedTotal,
    long totalCount,
    boolean truncated,
    boolean driftDetected,
    List<EffectiveElement> effective,
    long effectiveTotal,
    boolean effectiveTruncated
) {

    /** 影响事实元素：完整事实键 + 根显式来源引用（不返回完整路径组合）。 */
    public record FactElement(FactKey fact, List<SeedRef> seeds) {}

    /** 完整逻辑事实键（资源业务键 + canonical 操作码 + 条件身份）。 */
    public record FactKey(ResourceKey resource, String operationCode, ConditionRef conditionRef) {}

    /** 资源业务键（codeType 归一为非空默认值；防御面资源已软删时字段为 null）。 */
    public record ResourceKey(String resourceTypeCode, String resourceCode, String codeType) {}

    /**
     * 条件身份：NONE（无条件）/ EXISTING（既有公共条件，conditionId + 可见描述 conditionCode）/
     * INLINE（授权行内联条件，inlineConditionHash 为规范化 CEL 文本的 SHA-256——保存前后同一表达式
     * 身份不变，预览不需要合成临时 ID）。INLINE 的 requestItemRef 仅在该内联条件由本计划条目首次
     * 引入时非空（如 creates[0]、updates[1]）；已落库的内联条件与 explain 输出恒为 null。
     */
    public record ConditionRef(String kind, Long conditionId, String conditionCode,
                               String inlineConditionHash, String requestItemRef) {

        public static ConditionRef none() {
            return new ConditionRef("NONE", null, null, null, null);
        }

        public static ConditionRef existing(Long conditionId, String conditionCode) {
            return new ConditionRef("EXISTING", conditionId, conditionCode, null, null);
        }

        public static ConditionRef inline(String inlineConditionHash, String requestItemRef) {
            return new ConditionRef("INLINE", null, null, inlineConditionHash, requestItemRef);
        }
    }

    /** 根显式来源引用：现有显式授权返回 permissionId，预览新建来源返回请求条目位置——严格二选一。 */
    public record SeedRef(Long permissionId, String requestItemRef) {}

    /**
     * 生效单元格（T-ACCESS-174）：目标资源 × 操作码 × 生效来源链。
     * <p>scopeAll=true 为该类型的 ALL 虚拟行（resourceCode/codeType 为 null）；scopeAll=false 为
     * 实例行。单元格按 ResourceKey 各字段、scopeAll（实例在前 ALL 在后）、operationCode 的
     * 元组顺序排列；来源按 {@link SeedRef} 身份序排列。</p>
     */
    public record EffectiveElement(ResourceKey target, boolean scopeAll, String operationCode,
                                   List<EffectiveSource> sources) {}

    /**
     * 单条生效来源：一条授权（或 AUTO_DEP 推导事实）经（可能的）资源继承与操作蕴含闭包
     * 展开后命中本格的投影。
     *
     * @param seed             来源行引用：现有行 permissionId / 计划新建 requestItemRef /
     *                         AUTO_DEP 尚未物化的推导事实（两者均可空）
     * @param grantSource      MANUAL / AUTO_DEP / AUTHORITY_ROOT / BOOTSTRAP_SEED
     * @param inheritedFrom    资源继承段：来源授权所在资源（目标行自身或 ALL 行时为 null）
     * @param viaOperationCode 操作覆盖段：命中的授予操作码（本列直接授予时为 null）
     * @param conditionRef     来源条件身份（NONE / EXISTING / INLINE，含计划解析与计划引入的条件）
     * @param canGrant         来源是否可再授予（计划新建按请求值）
     * @param createdAt        来源行创建时间（计划新建为 null）
     * @param childCount       来源行直接子权限数（计划新建按计划 children 计数）
     */
    public record EffectiveSource(SeedRef seed, String grantSource, ResourceKey inheritedFrom,
                                  String viaOperationCode, ConditionRef conditionRef, boolean canGrant,
                                  LocalDateTime createdAt, int childCount) {}
}
