package cn.ac.fage.accessmesh.access.resource.service.domain.impl;

import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 映射事实服务软删已删资源的映射行（T-ACCESS-171）：资源删除入口盘点到的映射行在这里软删，
 * 路由集变化对应的准入快照配置代次递增随行完成（T-ACCESS-059 映射写路径口径）。
 */
@ExtendWith(MockitoExtension.class)
class ResourceApiMappingDomainServiceImplTest {

    private static final Long TENANT = 1L;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 7, 10, 0);

    @Mock private ResourceApiMappingMapper mappingMapper;
    @Mock private ServiceConfigMapper serviceConfigMapper;

    private ResourceApiMappingDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ResourceApiMappingDomainServiceImpl(mappingMapper, serviceConfigMapper);
    }

    @Test
    @DisplayName("按行软删后，每个所属服务的准入快照配置代次各递增一次；软删先于递增")
    void softDeletesRowsThenBumpsGenerationOncePerService() {
        when(mappingMapper.softDeleteBatch(TENANT, List.of(11L, 12L, 13L), AT)).thenReturn(3);

        int affected = service.softDeleteWithResources(TENANT,
            List.of(mapping(11L, "svc-a"), mapping(12L, "svc-b"), mapping(13L, "svc-a")), AT);

        assertThat(affected).isEqualTo(3);
        InOrder order = inOrder(mappingMapper, serviceConfigMapper);
        order.verify(mappingMapper).softDeleteBatch(TENANT, List.of(11L, 12L, 13L), AT);
        order.verify(serviceConfigMapper).incrementConfigGeneration(TENANT, "svc-a");
        order.verify(serviceConfigMapper).incrementConfigGeneration(TENANT, "svc-b");
        verify(serviceConfigMapper, times(2)).incrementConfigGeneration(any(), any());
    }

    @Test
    @DisplayName("入参全是已软删行（幂等重放）：路由集没有变化，不递增配置代次")
    void doesNotBumpGenerationWhenNoRowWasDeleted() {
        when(mappingMapper.softDeleteBatch(TENANT, List.of(11L), AT)).thenReturn(0);

        assertThat(service.softDeleteWithResources(TENANT, List.of(mapping(11L, "svc-a")), AT)).isZero();

        verifyNoInteractions(serviceConfigMapper);
    }

    @Test
    @DisplayName("空入参不碰任何表")
    void emptyInputTouchesNeitherTable() {
        assertThat(service.softDeleteWithResources(TENANT, List.of(), AT)).isZero();
        assertThat(service.softDeleteWithResources(TENANT, null, AT)).isZero();

        verifyNoInteractions(mappingMapper, serviceConfigMapper);
    }

    @Test
    @DisplayName("大集合按批软删（单批不超过 500 个绑定参数），配置代次仍每个服务只递增一次")
    void largeInputIsSoftDeletedInBatchesAndBumpsOncePerService() {
        List<ResourceApiMapping> mappings = new ArrayList<>();
        for (long id = 1; id <= 1200; id++) {
            mappings.add(mapping(id, id % 2 == 0 ? "svc-a" : "svc-b"));
        }
        when(mappingMapper.softDeleteBatch(eq(TENANT), any(), eq(AT)))
            .thenAnswer(invocation -> ((List<?>) invocation.getArgument(1)).size());

        assertThat(service.softDeleteWithResources(TENANT, mappings, AT)).isEqualTo(1200);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> batches = ArgumentCaptor.forClass(List.class);
        verify(mappingMapper, times(3)).softDeleteBatch(eq(TENANT), batches.capture(), eq(AT));
        assertThat(batches.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(batches.getAllValues().stream().flatMap(List::stream).toList())
            .hasSize(1200).isSorted().doesNotHaveDuplicates();
        verify(serviceConfigMapper).incrementConfigGeneration(TENANT, "svc-b");
        verify(serviceConfigMapper).incrementConfigGeneration(TENANT, "svc-a");
    }

    private static ResourceApiMapping mapping(Long id, String serviceCode) {
        ResourceApiMapping mapping = new ResourceApiMapping();
        mapping.setId(id);
        mapping.setServiceCode(serviceCode);
        return mapping;
    }
}
