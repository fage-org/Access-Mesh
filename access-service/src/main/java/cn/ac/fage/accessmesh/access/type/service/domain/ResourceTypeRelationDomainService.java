package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.type.entity.ResourceTypeRelation;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 资源类型逻辑关系领域服务（承接本包与跨包对 {@code resource_type_relation} 的读写）。
 * <p>
 * 遵循能力包 Mapper 边界硬契约：仅依赖本包 Mapper，无缓存直读，不声明独立事务（跟随调用方事务与锁域）。
 * </p>
 */
public interface ResourceTypeRelationDomainService {

    List<ResourceTypeRelation> selectByParentTypeIds(Long tenantId, Collection<Long> parentTypeIds, String relationKind);

    List<ResourceTypeRelation> selectByChildTypeIds(Long tenantId, Collection<Long> childTypeIds, String relationKind);

    /** 批量解析 childTypeId -> 排序去重后的有效 parentTypeCode 列表（relationKind 可空表示合并全部）。 */
    Map<Long, List<String>> findParentTypeCodesByChildTypeIds(Long tenantId, Collection<Long> childTypeIds, String relationKind);

    /** 批量解析 parentTypeId -> 排序去重后的有效 childTypeCode 列表（relationKind 可空表示合并 ASSOCIATION_PARENT 与 SUB_PERM_CHILD）。 */
    Map<Long, List<String>> findChildTypeCodesByParentTypeIds(Long tenantId, Collection<Long> parentTypeIds, String relationKind);

    /** 全量替换某子类型的 ASSOCIATION_PARENT 主类型集合。 */
    void replaceAssociationParents(Long tenantId, Long childTypeId, Collection<Long> parentTypeIds, Long actorId, LocalDateTime now);

    /** 全量替换某父类型的 SUB_PERM_CHILD 子权限白名单集合。 */
    void replaceSubPermChildren(Long tenantId, Long parentTypeId, Collection<Long> childTypeIds, Long actorId, LocalDateTime now);

    /** 清理涉及指定类型 ID 的全部关系边（类型删除时同事务调用）。 */
    void deleteByTypeIds(Long tenantId, Collection<Long> typeIds);
}
