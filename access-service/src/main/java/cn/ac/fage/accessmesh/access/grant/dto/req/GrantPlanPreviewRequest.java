package cn.ac.fage.accessmesh.access.grant.dto.req;

import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq.GrantPlan;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 预览专用授权计划请求（T-ACCESS-174，预览/保存请求解耦）。
 *
 * <p>与保存请求 {@link ApplyGrantPlanReq} 同源但不含 {@code expectedGrantVersion}：预览只读、
 * 不做版本漂移提示（不返回 {@code versionStale}），旧版本由保存时的 20082 拦截。plan 结构与
 * 校验复用保存请求的 {@link GrantPlan}（单一校验源）；三个列表全空 = 纯读形态，AppService
 * 按此分档门禁（空 plan 放行 ROLE:VIEW，非空保持 ROLE:MANAGE，2026-12-09 拍板）。</p>
 *
 * @param domainCode      可选；非空仅校验域存在性，不按域过滤
 * @param roleTypeCode    目标角色的角色类型编码
 * @param roleExternalId  目标角色的外部标识
 * @param plan            记录级授权计划（必填；空集表达「查看当前生效视图」）
 */
public record GrantPlanPreviewRequest(
    String domainCode,
    @NotBlank String roleTypeCode,
    @NotBlank String roleExternalId,
    @NotNull @Valid GrantPlan plan
) {

    /** 是否携带计划变更（任一列表非空）——空 plan 是纯读形态，门禁降为 ROLE:VIEW。 */
    public boolean hasPlanChanges() {
        return !plan.createItems().isEmpty() || !plan.updateItems().isEmpty() || !plan.removeIds().isEmpty();
    }
}
