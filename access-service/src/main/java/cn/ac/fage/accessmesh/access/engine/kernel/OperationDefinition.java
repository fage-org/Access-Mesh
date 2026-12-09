package cn.ac.fage.accessmesh.access.engine.kernel;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 请求内操作定义快照，隔离可变 ORM/缓存对象；读取来源由各自记忆桶表达。
 * <p>
 * 操作身份以主键 id 为准（授权行与依赖图直接引用）；{@code impliedOperationIds} 为该操作直接覆盖的
 * 同类型操作 ID（蕴含边出边），传递覆盖由 {@link OperationCatalog} 在内存中计算。
 * </p>
 */
public record OperationDefinition(Long id, Integer resourceType, String code, String name,
                           Long tenantId, Long createdBy, Long updatedBy,
                           Long deletedBy, LocalDateTime createdAt, LocalDateTime updatedAt,
                           LocalDateTime deletedAt, Long deleteFlag, Set<Long> impliedOperationIds) {
    public OperationDefinition {
        impliedOperationIds = impliedOperationIds == null ? Set.of() : Set.copyOf(impliedOperationIds);
    }

    /** 由操作定义行与其直接覆盖的操作 ID（蕴含边出边）构造快照。 */
    public static OperationDefinition of(cn.ac.fage.accessmesh.access.type.entity.OperationPermission row,
                                        Set<Long> impliedOperationIds) {
        return new OperationDefinition(row.getId(), row.getResourceType(), row.getCode(), row.getName(),
            row.getTenantId(), row.getCreatedBy(), row.getUpdatedBy(),
            row.getDeletedBy(), row.getCreatedAt(), row.getUpdatedAt(), row.getDeletedAt(), row.getDeleteFlag(),
            impliedOperationIds);
    }
}
