package cn.ac.fage.accessmesh.access.type.dto.resp;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 操作权限响应体
 * <p>
 * 返回操作权限的详细信息。操作身份以主键 id 为准；覆盖关系以蕴含边出边表达
 * （T-ACCESS-172 去位掩码，原 binaryBit/inheritMask 字段退役）。
 * </p>
 *
 * @param id                 操作权限ID
 * @param tenantId           租户ID
 * @param resourceTypeCode   资源类型编码
 * @param resourceTypeName   资源类型名称
 * @param code               操作权限编码，唯一标识
 * @param name               操作权限名称，用于显示
 * @param impliedOperationIds 本操作直接覆盖的操作 ID 集合（蕴含边出边，无出边为空列表）；
 *                           传递覆盖由引擎按蕴含边闭包计算，响应不展开
 * @param createdAt          创建时间
 * @param updatedAt          更新时间
 */
public record OperationPermissionResp(
    Long id,
    Long tenantId,
    String resourceTypeCode,
    String resourceTypeName,
    String code,
    String name,
    List<Long> impliedOperationIds,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {}
