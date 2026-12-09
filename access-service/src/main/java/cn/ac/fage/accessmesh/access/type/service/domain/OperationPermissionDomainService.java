package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 操作定义事实领域服务（Q-009 收敛产物，T-ACCESS-045）。
 * <p>
 * 承接他能力包（grant/resource/rule/domain）对 {@code operation_permission} 的读取。
 * 硬契约：仅依赖本包 mapper（不注入任何他能力包 bean，Spring 无环）；全部方法
 * <b>无缓存直读</b>（操作定义长 TTL 缓存目录已随 T-PERM-113 退役，判定面同口径每请求库读）：
 * 写校验面（PermissionGrantDomainServiceImpl 的 canGrant 刻意绕快照求新鲜防权限提升）
 * 与授权链路的按类型读取都依赖活库读；不声明独立事务（REQUIRED 跟随调用方）。
 * </p>
 */
public interface OperationPermissionDomainService {

    /**
     * 按资源类型值集合批量查询操作定义（IN 形态；空集短路返回空列表，禁产生 {@code IN ()}）。
     * 授权计划预检、角色权限列表的响应组装与来源解释的目标解析经此按类型读取（T-PERM-125）。
     *
     * @param tenantId      租户ID
     * @param resourceTypes 资源类型值集合
     * @return 操作定义列表
     */
    List<OperationPermission> selectByTenantAndResourceTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 按资源类型值集合 + 操作码集合批量查询（写校验新鲜读面，双 IN）。
     *
     * @param tenantId         租户ID
     * @param resourceTypeValues 资源类型值集合
     * @param operationCodes   操作码集合（大写）
     * @return 操作定义列表
     */
    List<OperationPermission> selectByTenantResourceTypesAndOpCodes(Long tenantId,
                                                                    Set<Integer> resourceTypeValues,
                                                                    Set<String> operationCodes);

    /**
     * 按 ID 集合查有效操作定义。
     *
     * @param tenantId 租户ID
     * @param ids      操作定义ID集合
     * @return 操作定义列表
     */
    List<OperationPermission> selectValidByIds(Long tenantId, Set<Long> ids);

    /**
     * 按资源类型值集合装载操作目录：操作定义 + 蕴含边传递闭包（T-ACCESS-172）。
     * 每次调用新鲜读库、不缓存；引擎判定面、自动授权推导与授权写校验共用同一装载口径。
     * 空集短路返回空映射；没有操作的类型不出现在结果中。
     *
     * @param tenantId      租户ID
     * @param resourceTypes 资源类型值集合
     * @return 资源类型值 → 操作目录
     */
    Map<Integer, OperationCatalog> selectCatalogsByResourceTypes(Long tenantId, Set<Integer> resourceTypes);
}
