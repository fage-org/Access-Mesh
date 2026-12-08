package cn.ac.fage.accessmesh.access.resource.service.domain;

import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.ResourceKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DependencyCompilerTest {
    private final DependencyCompiler compiler = new DependencyCompiler();
    private final ResourceKey a = new ResourceKey("REPORT", "a", null);
    private final ResourceKey b = new ResourceKey("REPORT", "b", null);
    private final ResourceKey c = new ResourceKey("REPORT", "c", null);

    @Test
    void shouldMergeRequiredOperationsAcrossDeclarations_withExactEdgeKey() {
        var result = compiler.compile("reports", List.of(
                declaration("first", a, b, "VIEW", List.of("VIEW")),
                declaration("second", a, b, "VIEW", List.of("UPDATE")),
                declaration("wildcard", a, b, null, List.of("VIEW"))),
                resources(), types(), operations(), List.of(), Set.of());
        assertThat(result.declarations()).allMatch(d -> d.reason() == null);
        // 每条目标操作一行：同一资源对按（触发操作, 目标操作）去重，触发操作不同即不同边
        assertThat(result.edges()).containsExactlyInAnyOrder(
                new DependencyCompiler.Edge(1L, 2L, 2L, 2L),
                new DependencyCompiler.Edge(1L, 2L, 2L, 4L),
                new DependencyCompiler.Edge(1L, 2L, null, 2L));
    }

    @Test
    void shouldEmitOneEdgePerRequiredOperation_andDeduplicateIdenticalEdges() {
        var result = compiler.compile("reports", List.of(
                declaration("pair", a, b, "VIEW", List.of("VIEW", "UPDATE")),
                declaration("echo", a, b, "VIEW", List.of("VIEW"))),
                resources(), types(), operations(), List.of(), Set.of());
        assertThat(result.declarations()).allMatch(d -> d.reason() == null);
        assertThat(result.declarations().stream().filter(r -> "pair".equals(r.declaration().declarationKey()))
            .findFirst().orElseThrow().edges()).containsExactly(
                new DependencyCompiler.Edge(1L, 2L, 2L, 2L),
                new DependencyCompiler.Edge(1L, 2L, 2L, 4L));
        assertThat(result.edges()).containsExactly(
                new DependencyCompiler.Edge(1L, 2L, 2L, 2L),
                new DependencyCompiler.Edge(1L, 2L, 2L, 4L));
    }

    @Test
    void shouldKeepEstablishedContribution_whenChangedDeclarationWouldCloseCycle() {
        var stable = declaration("z-stable", a, b, null, List.of("VIEW"));
        var changed = declaration("a-new", b, a, null, List.of("VIEW"));
        var result = compiler.compile("reports", List.of(changed, stable), resources(), types(), operations(),
                List.of(), Set.of(stable.businessKey()));
        assertThat(result.declarations()).anyMatch(d -> d.declaration().equals(changed) && "CYCLE".equals(d.reason()));
        assertThat(result.declarations()).anyMatch(d -> d.declaration().equals(stable) && d.reason() == null);
        assertThat(result.edges()).singleElement().satisfies(e -> {
            assertThat(e.sourceId()).isEqualTo(1L);
            assertThat(e.targetId()).isEqualTo(2L);
        });
    }

    @Test
    @DisplayName("判环在资源级进行，与触发/目标操作无关：操作维度不同的反向声明同样成环")
    void shouldRejectReverseDeclarationRegardlessOfOperationDimensions() {
        var result = compiler.compile("reports", List.of(
                declaration("forward", a, b, "VIEW", List.of("VIEW")),
                declaration("reverse", b, a, "UPDATE", List.of("UPDATE")),
                declaration("side", c, a, "VIEW", List.of("VIEW"))),
                resources(), types(), operations(), List.of(), Set.of());

        assertThat(result.declarations()).extracting(DependencyCompiler.Resolution::reason)
                .containsExactly(null, "CYCLE", null);
        // 成环声明不进图：其后 c→a 照常通过；产出只含通过的声明展开的边
        assertThat(result.edges()).containsExactlyInAnyOrder(
                new DependencyCompiler.Edge(1L, 2L, 2L, 2L),
                new DependencyCompiler.Edge(3L, 1L, 2L, 2L));
    }

    @Test
    @DisplayName("因操作/资源校验被拒的声明不进图：其后反向声明不得被误判成环")
    void shouldNotLetRejectedDeclarationPoisonCycleDetection() {
        var result = compiler.compile("reports", List.of(
                declaration("bad-operation", a, b, "VIEW", List.of("MISSING")),
                declaration("reverse", b, a, "VIEW", List.of("VIEW"))),
                resources(), types(), operations(), List.of(), Set.of());

        assertThat(result.declarations()).extracting(DependencyCompiler.Resolution::reason)
                .containsExactly("OPERATION_INVALID", null);
        assertThat(result.edges()).singleElement().isEqualTo(new DependencyCompiler.Edge(2L, 1L, 2L, 2L));
    }

    @Test
    void shouldRejectMissingOwnershipOperationAndSelfReferences_withoutAddingEdges() {
        var foreign = new ResourceKey("FOREIGN", "f", null);
        var unknown = new ResourceKey("UNKNOWN", "u", null);
        var result = compiler.compile("reports", List.of(
                declaration("owner", a, foreign, null, List.of("VIEW")),
                declaration("type", a, unknown, null, List.of("VIEW")),
                declaration("resource", a, c, null, List.of("VIEW")),
                declaration("operation", a, b, "MISSING", List.of("VIEW")),
                declaration("self", a, a, null, List.of("VIEW"))),
                Map.of(a, 1L, b, 2L), Map.of("REPORT", new DependencyCompiler.TypeInfo(100, "reports"),
                        "FOREIGN", new DependencyCompiler.TypeInfo(101, "other")), operations(), List.of(), Set.of());
        assertThat(result.edges()).isEmpty();
        assertThat(result.declarations()).extracting(DependencyCompiler.Resolution::reason)
                .containsExactlyInAnyOrder("CROSS_OWNER", "TYPE_MISSING", "RESOURCE_MISSING", "OPERATION_INVALID", "SELF_DEPENDENCY");
    }

    @Test
    void shouldRejectCycleThroughRetainedGraph_andPreserveRetainedGraph() {
        var existing = new DependencyCompiler.Edge(2L, 1L, null, 2L);
        var result = compiler.compile("reports", List.of(declaration("cycle", a, b, null, List.of("VIEW"))),
                resources(), types(), operations(), List.of(existing), Set.of());
        assertThat(result.declarations()).singleElement().extracting(DependencyCompiler.Resolution::reason).isEqualTo("CYCLE");
        assertThat(result.edges()).isEmpty();
    }

    private DependencyCompiler.Declaration declaration(String key, ResourceKey source, ResourceKey target,
                                                        String trigger, List<String> required) {
        return new DependencyCompiler.Declaration(key, source, trigger, target, required, null);
    }

    private Map<ResourceKey, Long> resources() { return Map.of(a, 1L, b, 2L, c, 3L); }
    private Map<String, DependencyCompiler.TypeInfo> types() {
        return Map.of("REPORT", new DependencyCompiler.TypeInfo(100, "reports"));
    }
    private List<OperationPermission> operations() {
        return List.of(operation("VIEW", 2), operation("UPDATE", 4));
    }
    private OperationPermission operation(String code, long id) {
        var operation = new OperationPermission();
        operation.setId(id);
        operation.setResourceType(100);
        operation.setCode(code);
        return operation;
    }
}
