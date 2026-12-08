package cn.ac.fage.accessmesh.perm.common.dto.resp;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 操作权限详情响应
 * <p>
 * 用于返回操作权限的详细信息。操作身份以主键 id 为准，授权行与依赖图直接引用该 ID
 * （T-ACCESS-172 去位掩码，不再有 binaryBit/inheritMask）。
 * </p>
 *
 * @param id                 操作权限 ID
 * @param tenantId           租户 ID
 * @param resourceTypeCode   资源类型码
 * @param resourceTypeName   资源类型名称
 * @param code               操作编码
 * @param name               操作名称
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
