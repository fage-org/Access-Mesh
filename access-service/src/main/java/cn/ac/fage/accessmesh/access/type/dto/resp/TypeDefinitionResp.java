package cn.ac.fage.accessmesh.access.type.dto.resp;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 类型定义响应体（T-ACCESS-169：返回强类型结构化元数据与关联类型编码列表）。
 */
public record TypeDefinitionResp(
    Long id,
    Long tenantId,
    String typeKey,
    String typeCode,
    Integer typeValue,
    String name,
    String description,
    Boolean isSystem,
    Integer sortOrder,
    String extra,
    LocalDateTime createdAt,
    String managedMode,
    String syncSourceService,
    String associationMode,
    List<String> associationParentTypeCodes,
    List<String> subPermChildTypeCodes,
    Long grantOriginRoleId,
    String ownerRoleTypeCode,
    String ownerRoleExternalId
) {}
