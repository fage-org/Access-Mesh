package cn.ac.fage.accessmesh.access.type.dto.resp;

import java.time.LocalDateTime;

/**
 * 操作蕴含边响应体
 * <p>
 * 一条边表示 parentOperation 覆盖 impliedOperation；操作 ID 为 operation_permission.id，
 * 编码为同类型下的操作编码，便于管理页直接展示。
 * </p>
 *
 * @param id                    蕴含边ID
 * @param resourceTypeCode      资源类型编码
 * @param parentOperationId     覆盖方操作ID
 * @param parentOperationCode   覆盖方操作编码
 * @param impliedOperationId    被覆盖操作ID
 * @param impliedOperationCode  被覆盖操作编码
 * @param createdAt             创建时间
 */
public record OperationImplicationResp(
    Long id,
    String resourceTypeCode,
    Long parentOperationId,
    String parentOperationCode,
    Long impliedOperationId,
    String impliedOperationCode,
    LocalDateTime createdAt
) {}
