package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;

/** 角色描述的不可变快照，隔离可变 ORM 对象。 */
public record RoleDescription(Long id, Integer roleType, String externalId, String name) {

    static RoleDescription from(AbstractRole row) {
        return new RoleDescription(row.getId(), row.getRoleType(), row.getExternalId(), row.getName());
    }
}
