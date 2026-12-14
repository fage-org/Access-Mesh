package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.cache.AdmissionRoutesSnapshot;
import cn.ac.fage.accessmesh.gateway.cache.GatewayCacheCatalog;
import cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.Fixture;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_INLINE;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_MANAGED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T-ACCESS-008 监控指标测试（T-ACCESS-059 / T-ACCESS-181 操作准入链适配）：固定 fail-closed
 * （open/stale 系列指标已随 fail-mode 删除）。
 * <p>
 * 指标命名：
 * <ul>
 *   <li>{@code gateway.perm.unreachable}（tag: source=snapshot|interface_admission；两层回源共用 snapshot）</li>
 *   <li>{@code gateway.perm.fallback}（tag: mode=closed, reason=denied|deadline_exceeded）</li>
 *   <li>{@code gateway.perm.local-decision}（tag: decision=ALLOW|FALLBACK|DENY|CONFIG_FAULT；
 *       本地判定四态分布，T-ACCESS-176）</li>
 * </ul>
 */
class PermissionFilterMetricsTest {

    private Fixture fx;

    @BeforeEach
    void setUp() {
        fx = new Fixture();
    }

    private static WebClientRequestException connectionRefused() {
        return new WebClientRequestException(
            new java.net.ConnectException("Connection refused"),
            HttpMethod.POST, URI.create("http://access-service/api/access/auth/interface-admission-routes"),
            HttpHeaders.EMPTY);
    }

    /** 两层远端都返回默认快照（候选为无条件 VIEW）。 */
    private void stubRemoteLayers() {
        when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
            .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
        when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenReturn(Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW")))));
    }

    /** FALLBACK 候选：要求命中但仅有不可下发的公共条件候选（引用主体/资源变量 → 回源在线判定）。 */
    private OperationCandidateEntry fallbackCandidate() {
        return new OperationCandidateEntry("EXAMPLE", "VIEW", 5L, false, "INSTANCE", CONDITION_MANAGED, null);
    }

    private OperationCandidateEntry candidate(String conditionKind, String expression) {
        return new OperationCandidateEntry("EXAMPLE", "VIEW", null, expression != null, "INSTANCE", conditionKind,
            expression);
    }

    private void stubOnlineAdmission() {
        when(fx.permissionClient.interfaceAdmission(anyString(), anyLong(), anyString(), anyString(), anyString(),
            isNull(), anyLong()))
            .thenReturn(Mono.just(R.ok(InterfaceAdmissionResp.mayEnter(Fixture.EXAMPLE_VIEW))));
    }

    private double counterValue(String name, String... tags) {
        return fx.meterRegistry.counter(name, tags).count();
    }

    // ─── unreachable 指标 ───

    @Nested
    class UnreachableMetrics {

        @Test
        void shouldIncrementUnreachableSnapshot_whenRoutesFetchFails() {
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.error(connectionRefused()));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW")))));

            fx.statusAfter(fx.filter(Duration.ofSeconds(5)), fx.exchange("/api/test"));

            assertThat(counterValue("gateway.perm.unreachable", "source", "snapshot")).isEqualTo(1.0);
            assertThat(counterValue("gateway.perm.unreachable", "source", "interface_admission")).isEqualTo(0.0);
        }

        @Test
        void shouldIncrementUnreachableSnapshot_whenCandidatesFetchFails() {
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.error(connectionRefused()));

            fx.statusAfter(fx.filter(Duration.ofSeconds(5)), fx.exchange("/api/test"));

            assertThat(counterValue("gateway.perm.unreachable", "source", "snapshot")).isEqualTo(1.0);
            assertThat(counterValue("gateway.perm.unreachable", "source", "interface_admission")).isEqualTo(0.0);
        }

        @Test
        void shouldIncrementUnreachableCheckInterface_whenFallbackFails() {
            // 两层缓存里是 FALLBACK 形态（条件候选不可本地评估），使 decide() 走在线准入回源
            fx.cacheLayers(fallbackCandidate());
            when(fx.permissionClient.interfaceAdmission(anyString(), anyLong(), anyString(), anyString(),
                anyString(), isNull(), anyLong()))
                .thenReturn(Mono.error(connectionRefused()));

            fx.statusAfter(fx.filter(Duration.ofSeconds(5)), fx.exchange("/api/test"));

            assertThat(counterValue("gateway.perm.unreachable", "source", "interface_admission")).isEqualTo(1.0);
            assertThat(counterValue("gateway.perm.unreachable", "source", "snapshot")).isEqualTo(0.0);
        }
    }

    // ─── 固定 fail-closed 指标 ───

    @Nested
    class FailClosedMetrics {

        @Test
        void shouldIncrementFallbackClosedDenied_whenUnreachable() {
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.error(connectionRefused()));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW")))));

            fx.statusAfter(fx.filter(Duration.ofSeconds(5)), fx.exchange("/api/test"));

            assertThat(counterValue("gateway.perm.fallback", "mode", "closed", "reason", "denied")).isEqualTo(1.0);
            assertThat(counterValue("gateway.perm.fallback", "mode", "closed", "reason", "deadline_exceeded"))
                .isEqualTo(0.0);
        }

        @Test
        void shouldIncrementDeadlineExceeded_whenLoadExceedsDeadline() {
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW"))))
                    .delayElement(Duration.ofSeconds(1)));

            fx.statusAfter(fx.filter(Duration.ofMillis(150)), fx.exchange("/api/test"));

            assertThat(counterValue("gateway.perm.fallback", "mode", "closed", "reason", "deadline_exceeded"))
                .isEqualTo(1.0);
            assertThat(counterValue("gateway.perm.fallback", "mode", "closed", "reason", "denied")).isEqualTo(0.0);
        }
    }

    // ─── 本地判定四态分布（T-ACCESS-176） ───

    @Nested
    class LocalDecisionMetrics {

        private double localDecision(String decision) {
            return counterValue("gateway.perm.local-decision", "decision", decision);
        }

        /** 把两层快照放进缓存后走一次判定；客户端地址未提供。 */
        private void decideWith(OperationCandidateEntry... candidates) {
            fx.cacheLayers(candidates);
            fx.statusAfter(fx.filter(Duration.ofSeconds(5)), fx.exchange("/api/test"));
        }

        private void assertOnly(String decision) {
            for (String other : List.of("ALLOW", "FALLBACK", "DENY", "CONFIG_FAULT")) {
                assertThat(localDecision(other)).as("gateway.perm.local-decision{decision=%s}", other)
                    .isEqualTo(other.equals(decision) ? 1.0 : 0.0);
            }
        }

        private void assertNoOnlineAdmission() {
            verify(fx.permissionClient, never())
                .interfaceAdmission(anyString(), anyLong(), anyString(), anyString(), anyString(), any(), anyLong());
        }

        @Test
        void shouldCountAllow_forUnconditionalBranch() {
            decideWith(fx.unconditional("VIEW"));
            assertOnly("ALLOW");
        }

        @Test
        void shouldCountAllow_whenPushableConditionPassesLocally() {
            decideWith(candidate(CONDITION_INLINE, "request.hour >= 0"));
            assertOnly("ALLOW");
            // 本地求值通过：不经过在线回源
            assertNoOnlineAdmission();
        }

        @Test
        void shouldCountDeny_whenPushableConditionFailsLocally() {
            decideWith(candidate(CONDITION_MANAGED, "request.hour < 0"));
            assertOnly("DENY");
            // 本地求值不通过：同样不经过在线回源
            assertNoOnlineAdmission();
        }

        @Test
        void shouldCountFallback_whenConditionIsNotPushable() {
            stubOnlineAdmission();
            decideWith(fallbackCandidate());
            assertOnly("FALLBACK");
        }

        @Test
        void shouldCountConfigFault_forUnknownConditionKind() {
            decideWith(candidate("WHATEVER", null));
            assertOnly("CONFIG_FAULT");
            assertNoOnlineAdmission();
        }

        @Test
        void shouldCountConfigFault_forUnknownSchemaVersionOnOneLayer() {
            // 两层各自校验版本：候选层不是当前协议版本（这里是拆分前的合并快照版本 3）即配置故障
            LocalDateTime now = LocalDateTime.now();
            fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES,
                Fixture.TENANT_ID, Fixture.SERVICE_CODE,
                AdmissionRoutesSnapshot.compile(fx.defaultRoutes()));
            fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES,
                Fixture.TENANT_ID, fx.candidatesKey().identifier(),
                new InterfaceAdmissionCandidatesResp(3, Fixture.TENANT_ID,
                    new InterfaceAdmissionCandidatesResp.Subject("USER", "10"),
                    Fixture.SERVICE_CODE, now, now.plusSeconds(60), List.of(fx.unconditional("VIEW")),
                    "OPERATION_ADMISSION", true, "UTC"));

            fx.statusAfter(fx.filter(Duration.ofSeconds(5)), fx.exchange("/api/test"));

            assertOnly("CONFIG_FAULT");
            assertNoOnlineAdmission();
        }
    }
}
