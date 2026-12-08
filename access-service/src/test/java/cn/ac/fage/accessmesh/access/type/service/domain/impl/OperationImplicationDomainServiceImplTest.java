package cn.ac.fage.accessmesh.access.type.service.domain.impl;

import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.mapper.OperationImplicationMapper;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 操作蕴含边写入口领域规则回归锁（T-ACCESS-172）：同类型校验、重复边与成环边（含自环、
 * 双向互相覆盖、传递闭合成环）拒绝且零写入；传递可达的冗余边合法；按类型分批读写。
 */
@ExtendWith(MockitoExtension.class)
class OperationImplicationDomainServiceImplTest {

    private static final Long TENANT = 1L;
    private static final Integer TYPE = 5;
    private static final Long OPERATOR = 9L;

    @Mock private OperationImplicationMapper mapper;

    private OperationImplicationDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new OperationImplicationDomainServiceImpl(mapper);
    }

    @Test
    void shouldInsertEdgeWhenAppendingItFormsNoCycle() {
        // 既有 UPDATE → VIEW、DELETE → VIEW
        existing(edge(1L, 12L, 11L), edge(2L, 13L, 11L));

        OperationImplication saved = service.addImplication(TENANT, operation(14L, "MANAGE"),
            operation(12L, "UPDATE"), OPERATOR);

        assertThat(saved.getResourceType()).isEqualTo(TYPE);
        assertThat(saved.getParentOpId()).isEqualTo(14L);
        assertThat(saved.getImpliedOpId()).isEqualTo(12L);
        assertThat(saved.getCreatedBy()).isEqualTo(OPERATOR);
        verify(mapper).insert(saved);
    }

    @Test
    void shouldAllowRedundantEdgeWhoseTargetIsAlreadyReachable() {
        // MANAGE → UPDATE → VIEW 已使 MANAGE 覆盖 VIEW；再显式声明 MANAGE → VIEW 不成环
        existing(edge(1L, 14L, 12L), edge(2L, 12L, 11L));

        service.addImplication(TENANT, operation(14L, "MANAGE"), operation(11L, "VIEW"), OPERATOR);

        ArgumentCaptor<OperationImplication> captor = ArgumentCaptor.forClass(OperationImplication.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getParentOpId()).isEqualTo(14L);
        assertThat(captor.getValue().getImpliedOpId()).isEqualTo(11L);
    }

    @Test
    void shouldRejectDuplicateDirectEdge() {
        existing(edge(1L, 12L, 11L));

        assertThatThrownBy(() -> service.addImplication(TENANT, operation(12L, "UPDATE"),
            operation(11L, "VIEW"), OPERATOR))
            .isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode())
                    .isEqualTo(AccessErrorCode.OPERATION_IMPLICATION_DUPLICATE.getCode()));

        verify(mapper, never()).insert(any(OperationImplication.class));
    }

    @Test
    void shouldRejectMutualCoverage() {
        // 已有 UPDATE → VIEW，追加 VIEW → UPDATE 即双向互相覆盖
        existing(edge(1L, 12L, 11L));

        assertCycle(11L, "VIEW", 12L, "UPDATE");
    }

    @Test
    void shouldRejectCycleClosedThroughTransitiveEdges() {
        // MANAGE → UPDATE → VIEW，追加 VIEW → MANAGE 闭合三节点环
        existing(edge(1L, 14L, 12L), edge(2L, 12L, 11L));

        assertCycle(11L, "VIEW", 14L, "MANAGE");
    }

    @Test
    void shouldRejectSelfLoopAsCycle() {
        // 自环是有向环的退化形态：与库内 CHECK (parent_op_id <> implied_op_id) 同一不变量，同码拒绝
        existing();

        assertCycle(12L, "UPDATE", 12L, "UPDATE");
    }

    @Test
    void shouldRejectEndpointsOfDifferentResourceTypesBeforeTouchingStorage() {
        OperationPermission foreign = operation(21L, "MANAGE");
        foreign.setResourceType(TYPE + 1);

        assertThatThrownBy(() -> service.addImplication(TENANT, operation(14L, "MANAGE"), foreign, OPERATOR))
            .isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(AccessErrorCode.PERM_INVALID_PARAM.getCode()));

        verifyNoInteractions(mapper);
    }

    @Test
    void shouldRemoveOnlyTheExactDirectedEdgeOfTheGivenType() {
        when(mapper.deleteEdge(TENANT, TYPE, 12L, 11L)).thenReturn(1);

        assertThat(service.removeImplication(TENANT, TYPE, 12L, 11L)).isTrue();

        verify(mapper).deleteEdge(TENANT, TYPE, 12L, 11L);
    }

    @Test
    void shouldTreatMissingEdgeAsIdempotentSkip() {
        when(mapper.deleteEdge(TENANT, TYPE, 12L, 11L)).thenReturn(0);

        // 未命中即「覆盖关系未变」：返回 false 供调用方跳过重算
        assertThat(service.removeImplication(TENANT, TYPE, 12L, 11L)).isFalse();

        verify(mapper).deleteEdge(TENANT, TYPE, 12L, 11L);
    }

    @Test
    void shouldTreatSelfLoopRemovalAsAbsentEdge() {
        // 自环被库内 CHECK 永久禁止：两端同一操作的移除请求等价于边不存在，
        // 不得因把同一 ID 放进 Set.of 抛重复元素异常（契约：边不存在时静默返回）
        assertThat(service.removeImplication(TENANT, TYPE, 11L, 11L)).isFalse();

        verifyNoInteractions(mapper);
    }

    @Test
    void shouldLoadEdgesByTypeAndByOperationInSqlBatches() {
        List<Integer> types = new ArrayList<>();
        List<Long> operationIds = new ArrayList<>();
        for (long id = 1; id <= 1200; id++) {
            types.add((int) id);
            operationIds.add(id);
        }
        when(mapper.selectByTenantAndResourceTypes(eq(TENANT), anySet()))
            .thenAnswer(invocation -> List.of(edge(1L, 2L, 3L)));
        when(mapper.selectByOperationIds(eq(TENANT), anySet()))
            .thenAnswer(invocation -> List.of(edge(1L, 2L, 3L)));

        assertThat(service.selectByResourceTypes(TENANT, new LinkedHashSet<>(types))).hasSize(3);
        assertThat(service.selectByOperationIds(TENANT, new LinkedHashSet<>(operationIds))).hasSize(3);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Integer>> typeBatches = ArgumentCaptor.forClass(Set.class);
        verify(mapper, times(3)).selectByTenantAndResourceTypes(eq(TENANT), typeBatches.capture());
        assertThat(typeBatches.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(typeBatches.getAllValues().stream().flatMap(Set::stream))
            .containsExactlyInAnyOrderElementsOf(types);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> operationBatches = ArgumentCaptor.forClass(Set.class);
        verify(mapper, times(3)).selectByOperationIds(eq(TENANT), operationBatches.capture());
        assertThat(operationBatches.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(operationBatches.getAllValues().stream().flatMap(Set::stream))
            .containsExactlyInAnyOrderElementsOf(operationIds);
    }

    @Test
    void shouldShortCircuitEmptyInputsWithoutTouchingStorage() {
        assertThat(service.selectByResourceTypes(TENANT, Set.of())).isEmpty();
        assertThat(service.selectByResourceTypes(TENANT, null)).isEmpty();
        assertThat(service.selectByOperationIds(TENANT, Set.of())).isEmpty();
        assertThat(service.selectByOperationIds(TENANT, null)).isEmpty();
        service.insertImplications(List.of());
        service.insertImplications(null);
        service.removeByResourceTypes(TENANT, Set.of());
        service.removeByResourceTypes(TENANT, null);

        verifyNoInteractions(mapper);
    }

    @Test
    void shouldFailWhenBatchInsertCountDoesNotMatch() {
        List<OperationImplication> edges = List.of(edge(null, 12L, 11L), edge(null, 13L, 11L));

        assertThatThrownBy(() -> service.insertImplications(edges))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldDeleteEdgesOfRemovedResourceTypesInSqlBatches() {
        List<Integer> types = new ArrayList<>();
        for (long id = 1; id <= 1200; id++) {
            types.add((int) id);
        }
        when(mapper.insertBatch(anyList())).thenAnswer(invocation -> {
            List<?> batch = invocation.getArgument(0);
            return batch.size();
        });

        service.insertImplications(List.of(edge(null, 12L, 11L), edge(null, 13L, 11L)));
        service.removeByResourceTypes(TENANT, new LinkedHashSet<>(types));

        verify(mapper).insertBatch(anyList());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Integer>> batches = ArgumentCaptor.forClass(Set.class);
        verify(mapper, times(3)).deleteByResourceTypes(eq(TENANT), batches.capture());
        assertThat(batches.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(batches.getAllValues().stream().flatMap(Set::stream))
            .containsExactlyInAnyOrderElementsOf(types);
    }

    private void existing(OperationImplication... edges) {
        when(mapper.selectByTenantAndResourceTypes(TENANT, Set.of(TYPE))).thenReturn(List.of(edges));
    }

    private void assertCycle(long parentId, String parentCode, long impliedId, String impliedCode) {
        assertThatThrownBy(() -> service.addImplication(TENANT, operation(parentId, parentCode),
            operation(impliedId, impliedCode), OPERATOR))
            .isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode())
                    .isEqualTo(AccessErrorCode.OPERATION_IMPLICATION_CYCLE.getCode()));

        verify(mapper, never()).insert(any(OperationImplication.class));
    }

    private static OperationPermission operation(long id, String code) {
        OperationPermission row = new OperationPermission();
        row.setId(id);
        row.setTenantId(TENANT);
        row.setResourceType(TYPE);
        row.setCode(code);
        row.setName(code);
        return row;
    }

    private static OperationImplication edge(Long id, long parentId, long impliedId) {
        OperationImplication edge = new OperationImplication();
        edge.setId(id);
        edge.setTenantId(TENANT);
        edge.setResourceType(TYPE);
        edge.setParentOpId(parentId);
        edge.setImpliedOpId(impliedId);
        return edge;
    }

    private static OperationImplication withType(OperationImplication edge, Integer resourceType) {
        edge.setResourceType(resourceType);
        return edge;
    }
}
