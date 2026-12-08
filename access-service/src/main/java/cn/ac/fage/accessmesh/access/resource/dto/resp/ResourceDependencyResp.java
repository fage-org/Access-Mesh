package cn.ac.fage.accessmesh.access.resource.dto.resp;

import java.time.LocalDateTime;

/**
 * 资源依赖关系响应体
 * <p>
 * 返回资源依赖关系的详细信息，包括源资源、目标资源、操作要求等。
 * 用于资源依赖查询接口的响应。
 * 编译图每条目标操作一行（T-ACCESS-172 去位掩码）：sourceOperationId 为空表示任意操作触发；
 * 操作码由后端批量反查一并回传（sourceOperationCode / requiredOperationCode），便于调用方直接展示，
 * 无需额外持有 OPERATION:VIEW 权限二次查询操作列表。
 * </p>
 *
 * @param id                    依赖关系ID
 * @param tenantId              租户ID
 * @param resourceEntityId      源资源实体ID
 * @param sourceResourceCode    源资源编码
 * @param sourceResourceTypeCode 源资源类型编码（type_definition 反查）
 * @param sourceResourceName    源资源名称
 * @param dependsOnResourceEntityId 目标资源实体ID
 * @param depResourceCode       目标资源编码
 * @param targetResourceTypeCode 目标资源类型编码（type_definition 反查）
 * @param targetResourceName    目标资源名称
 * @param sourceOperationId     触发操作 ID（operation_permission.id；null=任意操作触发）
 * @param sourceOperationCode   触发操作编码（sourceOperationId 为 null 或操作已失效时为 null）
 * @param requiredOperationId   被依赖资源需要自动补全的操作 ID（operation_permission.id）
 * @param requiredOperationCode 被依赖资源需要自动补全的操作编码（操作已失效时为 null）
 * @param description           依赖关系描述
 * @param ownerServiceCode      声明所属服务编码
 * @param maintainSource        维护来源（MANIFEST）
 * @param createdAt             创建时间
 * @param updatedAt             最后更新时间
 */
public record ResourceDependencyResp(
    Long id,
    Long tenantId,
    Long resourceEntityId,
    String sourceResourceCode,
    String sourceResourceTypeCode,
    String sourceResourceName,
    Long dependsOnResourceEntityId,
    String depResourceCode,
    String targetResourceTypeCode,
    String targetResourceName,
    Long sourceOperationId,
    String sourceOperationCode,
    Long requiredOperationId,
    String requiredOperationCode,
    String description,
    String ownerServiceCode,
    String maintainSource,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {}
