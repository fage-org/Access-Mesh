package cn.ac.fage.accessmesh.access.engine.util;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryBudgetExceededException;
import cn.ac.fage.accessmesh.access.engine.util.InterfaceAdmissionSnapshotAssembler.RouteRequirement;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 准入快照容量边界（两层各自计量，T-ACCESS-181）：载荷按 UTF-8 线格式字节计，越界整份按技术故障失败，
 * 不裁剪后返回成功。路由表那一层另有路由条数上限。
 */
class InterfaceAdmissionSnapshotLimitsTest {
    private final ObjectMapper json = JsonMapper.builder().configureForJackson2().findAndAddModules().build();
    private final InterfaceAdmissionCandidatesReq request = new InterfaceAdmissionCandidatesReq("USER", "1", "reports");
    private final LocalDateTime now = LocalDateTime.of(2026, 9, 29, 0, 0);
    private final List<RouteRequirement> routes = List.of(
        new RouteRequirement("POST", "/api/报表/查看", new AdmissionRequirement("REPORT", "VIEW")));

    @Test
    void should_bindSafeDefaultsAndRejectOversizedRoutesBeforeGatewayDecoding() throws Exception {
        var source = new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(java.util.Map.of());
        EngineLimits limits = new org.springframework.boot.context.properties.bind.Binder(source)
            .bindOrCreate("accessmesh.query.limits", EngineLimits.class);
        var large = java.util.stream.IntStream.range(0, 1000).mapToObj(i ->
            new RouteRequirement("POST", "/api/report/" + "r".repeat(200) + i,
                new AdmissionRequirement("REPORT", "VIEW"))).toList();
        assertThatThrownBy(() -> assembler(limits).assembleRoutes(1L, "reports", 1, now, now.plusSeconds(10), large))
            .isInstanceOf(QueryBudgetExceededException.class).hasMessageContaining("SNAPSHOT_BYTES");
        var accepted = assembler(limits).assembleRoutes(1L, "reports", 1, now, now.plusSeconds(10), large.subList(0, 600));
        assertThat(accepted.routes()).hasSize(600);
        assertThat(json.writeValueAsBytes(cn.ac.fage.accessmesh.common.model.R.ok(accepted)).length).isLessThan(256 * 1024);
    }

    @Test
    void should_measureUtf8WireBytesAndRejectWholeRouteTableWithoutDroppingRoutes() throws Exception {
        var expected = assembler(0, 0).assembleRoutes(1L, "reports", 1, now, now.plusSeconds(10), routes);
        int length = json.writeValueAsBytes(expected).length;
        assertThat(assembler(1, length).assembleRoutes(1L, "reports", 1, now, now.plusSeconds(10), routes)).isEqualTo(expected);
        assertThatThrownBy(() -> assembler(1, length - 1).assembleRoutes(1L, "reports", 1, now, now.plusSeconds(10), routes))
            .isInstanceOf(QueryBudgetExceededException.class).hasMessageContaining("SNAPSHOT_BYTES");
        assertThatThrownBy(() -> assembler(1, 0).assembleRoutes(1L, "reports", 1, now, now.plusSeconds(10),
            List.of(routes.getFirst(), routes.getFirst())))
            .isInstanceOf(QueryBudgetExceededException.class).hasMessageContaining("SNAPSHOT_ROUTES");
    }

    @Test
    void should_measureCandidatesLayerAgainstTheSameByteBoundary() {
        // 同一份容量预算对候选层独立计量：越界整份失败，不丢候选后返回成功
        var large = java.util.stream.IntStream.range(0, 1000).mapToObj(i -> new OperationCandidateEntry(
            "REPORT", "VIEW", (long) i, true, "INSTANCE", "INLINE", "request.hour >= 9 && " + "x".repeat(300))).toList();
        assertThatThrownBy(() -> assembler(1, 245_760).assembleCandidates(1L, request, now, now.plusSeconds(10), large))
            .isInstanceOf(QueryBudgetExceededException.class).hasMessageContaining("SNAPSHOT_BYTES");

        List<OperationCandidateEntry> one = List.of(large.getFirst());
        int length = json.writeValueAsBytes(assembler(0, 0).assembleCandidates(1L, request, now, now.plusSeconds(10), one)).length;
        assertThat(assembler(1, length).assembleCandidates(1L, request, now, now.plusSeconds(10), one).operationCandidates())
            .containsExactlyElementsOf(one);
        assertThatThrownBy(() -> assembler(1, length - 1).assembleCandidates(1L, request, now, now.plusSeconds(10), one))
            .isInstanceOf(QueryBudgetExceededException.class).hasMessageContaining("SNAPSHOT_BYTES");
    }

    private InterfaceAdmissionSnapshotAssembler assembler(long count, long bytes) {
        EngineLimits limits = new EngineLimits(0, 0, 0, 0, 0, 0, 0, 0, 0, count, bytes, Duration.ZERO);
        return assembler(limits);
    }

    private InterfaceAdmissionSnapshotAssembler assembler(EngineLimits limits) {
        return new InterfaceAdmissionSnapshotAssembler(mock(OperationPermissionMapper.class),
            mock(TypeResolutionService.class), json, limits, ZoneOffset.UTC);
    }
}
