package cn.ac.fage.accessmesh.access.sync.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 抽象角色 full-sync scope。
 *
 * @param sourceService      调用方服务编码
 * @param roleTypeCode       角色类型编码（调用方自有 role_type；预置类型在入口拒绝，见契约 §10.6）
 * @param treeRootExternalId 树根外部 ID
 */
public record AbstractRoleSyncScope(
        @NotBlank String sourceService,
        @NotBlank String roleTypeCode,
        @NotBlank String treeRootExternalId
) {
}
