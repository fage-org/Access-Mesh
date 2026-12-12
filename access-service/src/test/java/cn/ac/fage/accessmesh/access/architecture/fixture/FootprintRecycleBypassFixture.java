package cn.ac.fage.accessmesh.access.architecture.fixture;

import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 架构断言负向自证夹具（T-ACCESS-178）：故意在共享方法 {@code ResourceDeletionDomainServiceImpl.recycleResourceFootprint}
 * 之外直接调用或以方法引用消费 {@code ResourceApiMappingDomainService.softDeleteWithResources} 与
 * {@code RoleResourcePermissionDomainService.recycleGrantsOnResources}，同时包含一个无关同名方法用于自证零误报。
 * 仅被 {@code ResourceFootprintRecycleBoundaryTest} 显式导入自证规则有牙——主断言的
 * {@code DO_NOT_INCLUDE_TESTS} 不含测试源集，本类永不进入主扫描面；禁止在任何测试/生产逻辑中实际调用。
 */
public class FootprintRecycleBypassFixture {

    private final ResourceApiMappingDomainService apiMappings;
    private final RoleResourcePermissionDomainService grants;
    private final UnrelatedSameNameTarget unrelated;

    public FootprintRecycleBypassFixture(ResourceApiMappingDomainService apiMappings,
                                         RoleResourcePermissionDomainService grants,
                                         UnrelatedSameNameTarget unrelated) {
        this.apiMappings = apiMappings;
        this.grants = grants;
        this.unrelated = unrelated;
    }

    /** 违规调用点（永不执行）：绕过共享方法直接调用映射行随行软删。 */
    public int directMappingBypass(Long tenantId, List<ResourceApiMapping> mappings, LocalDateTime at) {
        return apiMappings.softDeleteWithResources(tenantId, mappings, at);
    }

    /** 违规调用点（永不执行）：绕过共享方法直接调用资源侧授权回收。 */
    public RoleResourcePermissionDomainService.GrantRecycleResult directGrantBypass(
        Long tenantId, List<Long> resourceIds, LocalDateTime at) {
        return grants.recycleGrantsOnResources(tenantId, resourceIds, at);
    }

    /** 违规方法引用点（永不执行）：以方法引用消费回收入口同样算违规。 */
    public TriFunction<Long, List<Long>, LocalDateTime, RoleResourcePermissionDomainService.GrantRecycleResult>
    methodRefBypass() {
        return grants::recycleGrantsOnResources;
    }

    /** 对照点（永不执行）：无关类上的同名方法不得触发误报。 */
    public int unrelatedSameNameCall(Long tenantId) {
        return unrelated.softDeleteWithResources(tenantId);
    }

    @FunctionalInterface
    public interface TriFunction<A, B, C, R> {
        R apply(A a, B b, C c);
    }

    /** 无关类：故意声明同名方法以自证字节码目标类型过滤无误报。 */
    public static class UnrelatedSameNameTarget {
        public int softDeleteWithResources(Long tenantId) {
            return 0;
        }
    }
}
