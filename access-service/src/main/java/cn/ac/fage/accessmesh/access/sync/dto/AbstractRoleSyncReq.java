package cn.ac.fage.accessmesh.access.sync.dto;

import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.Map;

/**
 * 抽象角色同步请求
 * <p>
 * 详见 docs/design/access-service-api-contract.md §19.4。
 * </p>
 *
 * @param operation             UPSERT / DISABLE / DELETE
 * @param roleTypeCode          角色类型编码（调用方自有 role_type；预置类型在入口拒绝，见契约 §10.6）
 * @param roleExternalId        外部稳定 ID
 * @param name                  名称
 * @param parentRoleTypeCode    父角色类型编码（可选，须与 roleTypeCode 一致；跨类型按 PARENT_TYPE_MISMATCH 拒绝）
 * @param parentRoleExternalId  父角色外部 ID（可选）
 * @param treeRootExternalId    树根外部 ID（用于 scopeKey）
 * @param status                状态值（可选）
 * @param sortOrder             排序（可选）
 * @param extra                 扩展属性（Map，落库时由实现端序列化为 JSON 文本）
 * @param sourceService         调用方服务编码
 * @param sourceEntityType      来源实体类型（可选）
 * @param sourceEntityId        来源实体 ID（可选）
 * @param syncVersion           同步事件版本
 */
public record AbstractRoleSyncReq(
        @NotBlank String operation,
        @NotBlank String roleTypeCode,
        @NotBlank String roleExternalId,
        String name,
        String parentRoleTypeCode,
        String parentRoleExternalId,
        @NotBlank String treeRootExternalId,
        Integer status,
        Integer sortOrder,
        Map<String, Object> extra,
        @NotBlank String sourceService,
        String sourceEntityType,
        String sourceEntityId,
        @NotNull @Valid SyncVersionRef syncVersion
) {
}
