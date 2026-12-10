package cn.ac.fage.accessmesh.access.grant.dto.req;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 授撤影响预览请求（T-PERM-073，契约 §11.4.1；T-ACCESS-174 内层解耦为预览专用请求，并补齐单类型过滤与分段开关）。
 *
 * <p>内层 {@code request} 为预览专用 {@link GrantPlanPreviewRequest}（无版本字段）；预览与保存
 * 共用 {@code prepare} 纯准备校验，预览无数据库写入（内联条件在 prepare 内完成编译/规范化/
 * 哈希，预览与保存后的条件身份一致）。空 plan 为纯读形态（授权矩阵生效视图），非空 plan 为草稿预览。</p>
 *
 * @param request                   预览专用授权计划请求（T-ACCESS-174 解耦）
 * @param maxItems                  展示预算（1..2000，缺省 500；只截断展示，不影响完整计算）
 * @param effectiveResourceTypeCode 可选：限定生效集合仅投影指定资源类型（缺省/空白=全类型；未知类型 fail-closed 返回空集）
 * @param includeImpact             可选：是否计算授撤影响段（added/removed/retained/driftDetected），缺省 true
 * @param includeEffective          可选：是否计算生效集合段（effective/effectiveTotal/effectiveTruncated），缺省 true
 */
public record PreviewGrantPlanReq(
    @NotNull @Valid GrantPlanPreviewRequest request,
    @Min(1) @Max(2000) Integer maxItems,
    String effectiveResourceTypeCode,
    Boolean includeImpact,
    Boolean includeEffective
) {

    /** 兼容便捷构造：全类型 + 影响段与生效段双开。 */
    public PreviewGrantPlanReq(GrantPlanPreviewRequest request, Integer maxItems) {
        this(request, maxItems, null, null, null);
    }

    public int resolvedMaxItems() {
        return maxItems == null ? 500 : maxItems;
    }

    public String resolvedEffectiveResourceTypeCode() {
        return effectiveResourceTypeCode == null || effectiveResourceTypeCode.isBlank()
            ? null : effectiveResourceTypeCode.trim();
    }

    public boolean resolvedIncludeImpact() {
        return !Boolean.FALSE.equals(includeImpact);
    }

    public boolean resolvedIncludeEffective() {
        return !Boolean.FALSE.equals(includeEffective);
    }
}
