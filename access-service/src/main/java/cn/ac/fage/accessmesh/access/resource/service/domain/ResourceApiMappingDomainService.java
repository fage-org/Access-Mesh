package cn.ac.fage.accessmesh.access.resource.service.domain;

import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 资源 API 映射事实领域服务（Q-009 收敛产物，T-ACCESS-045）。
 * <p>
 * 承接他能力包（type 能力包的操作删除引用守卫与覆盖变更失效盘点）对 {@code resource_api_mapping}
 * 的读取，以及统一资源删除入口的足迹回收对待删资源映射行的盘点与软删。
 * 硬契约：仅依赖本包 mapper（Spring 无环）；无缓存直读；不声明独立事务（REQUIRED 跟随调用方）。
 * </p>
 */
public interface ResourceApiMappingDomainService {

    /** 操作删除引用守卫：候选操作仍被有效映射的 required_operation_id 引用时整批拒绝；改绑或删除映射后才允许删除。 */
    void assertOperationsUnreferenced(Long tenantId, Set<Long> operationIds);

    /** 按操作所属类型取服务安全超集，覆盖操作覆盖关系（蕴含边）变更。 */
    Set<String> selectServiceCodesByRequiredOperationTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 按资源实体 ID 集合查询 API 映射行（统一资源删除入口的足迹回收盘点消费）。
     *
     * @param tenantId         租户ID
     * @param resourceEntityIds 资源实体ID集合
     * @return API 映射列表
     */
    List<ResourceApiMapping> selectByResourceEntityIds(Long tenantId, Set<Long> resourceEntityIds);

    /**
     * 软删随资源行一并失效的映射行。映射行留着，被删资源的路由就仍是注册状态，所以调用方在资源行软删
     * 之前调用本方法；映射行软删与路由集变化对应的准入快照配置代次递增在这里一并完成（T-ACCESS-059：
     * 映射写路径一律递增，准入快照构建以构建前后代次比对自保），调用方无需各自补递增。入参为盘点到的
     * 有效映射行。
     * <p>
     * 生产调用方只有统一资源删除入口的共享方法 {@code ResourceDeletionDomainService.recycleResourceFootprint}
     * （资源删除、投影清理与类型删除三条路径经它共用；T-ACCESS-178，调用方锁定见架构测试
     * {@code ResourceFootprintRecycleBoundaryTest}）。
     * </p>
     * @param tenantId   租户ID
     * @param mappings   待软删的有效映射行（按行 id 软删，服务编码取自行上）
     * @param deletedAt  删除时间
     * @return 实际软删的行数；为 0 时不递增配置代次
     */
    int softDeleteWithResources(Long tenantId, List<ResourceApiMapping> mappings, LocalDateTime deletedAt);
}
