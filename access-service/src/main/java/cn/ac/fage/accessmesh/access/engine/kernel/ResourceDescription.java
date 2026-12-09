package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;

/** 资源描述的不可变快照，隔离可变 ORM 对象；只承载展示所需字段。 */
public record ResourceDescription(Long id, Integer resourceType, String code, String codeType, String name,
                                  Long parentId, String path, Integer status, String ownerServiceCode,
                                  String maintainSource, String extra) {

    static ResourceDescription from(ResourceEntity row) {
        return new ResourceDescription(row.getId(), row.getResourceType(), row.getCode(), row.getCodeType(),
            row.getName(), row.getParentId(), row.getPath(), row.getStatus(), row.getOwnerServiceCode(),
            row.getMaintainSource(), row.getExtra());
    }
}
