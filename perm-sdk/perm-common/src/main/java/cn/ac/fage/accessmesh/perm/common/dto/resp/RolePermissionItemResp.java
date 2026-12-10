package cn.ac.fage.accessmesh.perm.common.dto.resp;

import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;

import java.time.LocalDateTime;

/**
 * 角色权限条目响应体
 * <p>
 * 返回单个角色权限配置条目的详细信息。
 * 用于角色权限配置的响应。
 * </p>
 *
 * @param id                   权限配置ID
 * @param resourceTypeCode     资源类型编码
 * @param resourceCode         资源编码
 * @param codeType             编码类型
 * @param resourceName         资源名称
 * @param operationPermissionId 授予的操作 ID（operation_permission.id，T-ACCESS-172 取代 grantedBits）
 * @param operationCode        操作编码
 * @param canGrant             是否可授予他人
 * @param conditionCode        公共条件编码；未引用公共条件时为 null
 * @param scopeMode            范围模式
 * @param dependOn             依赖的权限ID，无依赖时为null
 * @param grantSource          授权来源：MANUAL（手工授权）/ AUTO_DEP（依赖自动）/ AUTHORITY_ROOT（授权根种子，只读）/ BOOTSTRAP_SEED（平台初始化种子，只读）
 * @param createdAt            创建时间
 * @param childCount           直接子权限数量
 * @param inlineCondition      内联条件表达式（规范化 CEL 文本，T-ACCESS-175）；与 conditionCode 二选一，无条件时为 null
 */
public record RolePermissionItemResp(
    Long id,
    String resourceTypeCode,
    String resourceCode,
    String codeType,
    String resourceName,
    Long operationPermissionId,
    String operationCode,
    Boolean canGrant,
    String conditionCode,
    ScopeMode scopeMode,
    Long dependOn,
    String grantSource,
    LocalDateTime createdAt,
    long childCount,
    String inlineCondition
) {}
