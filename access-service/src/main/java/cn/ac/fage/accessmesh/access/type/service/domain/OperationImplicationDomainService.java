package cn.ac.fage.accessmesh.access.type.service.domain;

import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 操作蕴含边领域服务（T-ACCESS-172，重构方案 §2.1）。
 * <p>
 * 承接 engine / grant / resource 对 {@code operation_implication} 的读取，以及蕴含边写入口的领域规则
 * （两端有效性、查重、禁环）。硬契约同 {@link OperationPermissionDomainService}：仅依赖本包 mapper、
 * 无缓存直读、不声明独立事务；写入口的 {@code RESOURCE_ENTITY} 树写锁与门禁由调用方 AppService 持有。
 * </p>
 */
public interface OperationImplicationDomainService {

    /**
     * 按资源类型值集合批量读取蕴含边（引擎按类型装载操作目录、列表响应组装共用；空集短路返回空列表）。
     *
     * @param tenantId      租户ID
     * @param resourceTypes 资源类型值集合
     * @return 蕴含边列表
     */
    List<OperationImplication> selectByResourceTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 读取租户全部蕴含边（覆盖关系列表不带类型过滤时使用）。
     *
     * @param tenantId 租户ID
     * @return 蕴含边列表（按 ID 升序）
     */
    List<OperationImplication> selectByTenantId(Long tenantId);

    /**
     * 以候选操作为任意一端的蕴含边（操作删除引用守卫的输入；空集短路返回空列表）。
     *
     * @param tenantId     租户ID
     * @param operationIds 操作 ID 集合
     * @return 蕴含边列表
     */
    List<OperationImplication> selectByOperationIds(Long tenantId, Set<Long> operationIds);

    /**
     * 新增一条蕴含边：两端须为同租户、同 resource_type 的有效操作且不相同；重复边与成环边
     * （含有向环与双向互相覆盖）拒绝。调用方须已持 RESOURCE_ENTITY 树写锁并在锁内解析两端操作。
     *
     * @param tenantId   租户ID
     * @param parent     覆盖方操作（锁内读取的有效行）
     * @param implied    被覆盖操作（锁内读取的有效行）
     * @param operatorId 操作者ID
     * @return 落库后的蕴含边
     */
    OperationImplication addImplication(Long tenantId, OperationPermission parent, OperationPermission implied, Long operatorId);

    /**
     * 物理删除一条蕴含边；边不存在时静默跳过（幂等，对齐操作批删的未命中跳过语义）。
     *
     * @param tenantId     租户ID
     * @param resourceType 资源类型值
     * @param parentOpId   覆盖方操作 ID
     * @param impliedOpId  被覆盖操作 ID
     * @return 是否真的删除了边；false 表示边本就不存在，覆盖关系未变，调用方无需触发重算与失效
     */
    boolean removeImplication(Long tenantId, Integer resourceType, Long parentOpId, Long impliedOpId);

    /**
     * 批量写入蕴含边（类型创建时预置 CRUD 覆盖关系；调用方保证两端有效且不成环）。
     *
     * @param edges 蕴含边列表（非空）
     */
    void insertImplications(List<OperationImplication> edges);

    /**
     * 物理删除资源类型下的全部蕴含边（类型删除级联：两端操作随类型一并下线；空集短路）。
     *
     * @param tenantId      租户ID
     * @param resourceTypes 被删除的资源类型值集合
     */
    void removeByResourceTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 出边邻接表：覆盖方操作 ID → 其直接覆盖的操作 ID 集合（禁环判定与闭包计算的共同输入）。
     *
     * @param edges 蕴含边集合
     * @return 邻接表（可变，按输入顺序）
     */
    static Map<Long, Set<Long>> adjacency(Collection<OperationImplication> edges) {
        Map<Long, Set<Long>> adjacency = new java.util.LinkedHashMap<>();
        for (OperationImplication edge : edges) {
            adjacency.computeIfAbsent(edge.getParentOpId(), ignored -> new java.util.LinkedHashSet<>())
                .add(edge.getImpliedOpId());
        }
        return adjacency;
    }
}
