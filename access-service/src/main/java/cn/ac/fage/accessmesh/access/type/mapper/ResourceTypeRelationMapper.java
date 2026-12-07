package cn.ac.fage.accessmesh.access.type.mapper;

import cn.ac.fage.accessmesh.access.type.entity.ResourceTypeRelation;
import com.mybatisflex.core.BaseMapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/**
 * 资源类型逻辑关系数据访问接口。
 */
public interface ResourceTypeRelationMapper extends BaseMapper<ResourceTypeRelation> {

    List<ResourceTypeRelation> selectByParentTypeIds(@Param("tenantId") Long tenantId,
                                                     @Param("parentTypeIds") Collection<Long> parentTypeIds,
                                                     @Param("relationKind") String relationKind);

    List<ResourceTypeRelation> selectByChildTypeIds(@Param("tenantId") Long tenantId,
                                                    @Param("childTypeIds") Collection<Long> childTypeIds,
                                                    @Param("relationKind") String relationKind);

    int deleteByChildTypeIdAndKind(@Param("tenantId") Long tenantId,
                                   @Param("childTypeId") Long childTypeId,
                                   @Param("relationKind") String relationKind);

    int deleteByParentTypeIdAndKind(@Param("tenantId") Long tenantId,
                                    @Param("parentTypeId") Long parentTypeId,
                                    @Param("relationKind") String relationKind);

    int deleteByTypeIds(@Param("tenantId") Long tenantId,
                        @Param("typeIds") Collection<Long> typeIds);

    int insertRelations(@Param("rows") List<ResourceTypeRelation> rows);
}
