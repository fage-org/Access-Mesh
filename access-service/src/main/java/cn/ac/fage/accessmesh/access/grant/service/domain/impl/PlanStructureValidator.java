package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 授权计划预检组件一（包私有，零 Bean 依赖）：计划形状守卫。
 * <p>
 * 只读请求本身，不触库，在任何装载之前校验 API 类型拒绝、空计划、updates/removes 各自去重及互斥。
 * </p>
 */
final class PlanStructureValidator {

    /** 阶段 1 计划形状：API 类型拒绝、空计划、updates/removes 各自不重复且互斥。 */
    void validatePlanShape(GrantPlanContext ctx) {
        List<ApplyGrantPlanReq.CreateItem> createItems = ctx.plan.createItems();
        for (ApplyGrantPlanReq.CreateItem create : createItems) {
            GrantPlanContext.rejectApiGrant(create.key().resourceTypeCode());
            create.childItems().forEach(child -> GrantPlanContext.rejectApiGrant(child.resourceTypeCode()));
        }
        List<ApplyGrantPlanReq.UpdateItem> updateItems = ctx.plan.updateItems();
        List<Long> removeIds = ctx.plan.removeIds();
        if (createItems.isEmpty() && updateItems.isEmpty() && removeIds.isEmpty()) {
            throw GrantPlanContext.biz(AccessErrorCode.GRANT_REQUEST_EMPTY);
        }

        assertDistinct(updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::id).toList(),
            "plan.updates contains duplicate id");
        assertDistinct(removeIds, "plan.removes contains duplicate id");
        ctx.createItems = createItems;
        ctx.updateItems = updateItems;
        ctx.removeIds = removeIds;
        ctx.updateIds = updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::id)
            .collect(Collectors.toSet());
        ctx.removeIdSet = new HashSet<>(removeIds);
        if (!Collections.disjoint(ctx.updateIds, ctx.removeIdSet)) {
            throw GrantPlanContext.validation("The same permission id cannot be updated and removed");
        }
    }

    private static void assertDistinct(Collection<Long> ids, String message) {
        if (ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size() != ids.size()) {
            throw GrantPlanContext.validation(message);
        }
    }
}
