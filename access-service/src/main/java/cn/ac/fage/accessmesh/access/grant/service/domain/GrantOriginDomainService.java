package cn.ac.fage.accessmesh.access.grant.service.domain;

import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * 类型授权根领域服务（T-PERM-062 / T-ACCESS-169）：自定义 resource_type 首授基座的生命周期维护。
 * <p>
 * 所有者角色 ID 持久化于结构化列 {@code type_definition.grant_origin_role_id}，
 * 缺省指向租户引导管理员角色 {@code BASIC_ROLE/bootstrap-admin}。
 * </p>
 */
public interface GrantOriginDomainService {

    String DEFAULT_OWNER_ROLE_TYPE_CODE = "BASIC_ROLE";
    String DEFAULT_OWNER_ROLE_EXTERNAL_ID = "bootstrap-admin";

    /**
     * 按角色业务键解析并校验所有者角色 ID（均为空时回退缺省引导角色；仅接受启用态 BASIC_ROLE）。
     */
    Long resolveOwnerRoleIdByBusinessKey(Long tenantId, String roleTypeCode, String roleExternalId);

    /**
     * 解析类型定义当前对应的所有者角色 ID：优先取结构化列 {@code grant_origin_role_id}，
     * 为空时回退缺省引导角色；校验角色同租户有效（20001）且启用（20003）。
     */
    Long resolveOwnerRoleId(Long tenantId, TypeDefinition typeDef);

    /**
     * 按角色 ID 集合反查所有者列引用并格式化命中明细（deleteRoles 与角色同步删除路径共用守卫）。
     * 覆盖显式 {@code grant_origin_role_id} 引用及缺省引用（{@code grant_origin_role_id IS NULL} 且命中引导角色）。
     *
     * @return 命中明细串；null = 无引用
     */
    String resolveGrantOriginReferenceDetail(Long tenantId, Collection<Long> roleIds);

    /**
     * 落授权根种子行（幂等 insert-if-absent；同事务随类型生命周期写路径回滚）。
     */
    void seedAuthorityRootGrants(Long tenantId, Long ownerRoleId, Integer typeValue,
                                 Collection<Long> operationBits, Long operatorId);

    /**
     * 所有者变更迁移：先软删该类型全部 AUTHORITY_ROOT 行，再向新所有者补齐全部有效操作位种子。
     */
    Set<Long> rematerializeAuthorityRootGrants(Long tenantId, Integer typeValue,
                                               Long newOwnerRoleId, Long operatorId);

    /**
     * 操作位变更联动迁移：软删旧位种子并向所有者补种新位。
     */
    Set<Long> migrateOperationAuthorityRootGrants(Long tenantId, Long ownerRoleId, Integer typeValue,
                                                  Long fromBit, Long toBit, Long operatorId);

    /**
     * 操作删除级联清理：软删指定「类型 × 操作位」的全部种子行。
     */
    Set<Long> removeOperationAuthorityRootGrants(Long tenantId, Map<Integer, Set<Long>> bitsByTypeValue);

    /** 所有者角色业务键值对象 */
    record GrantOriginRole(String roleTypeCode, String roleExternalId) {}
}
