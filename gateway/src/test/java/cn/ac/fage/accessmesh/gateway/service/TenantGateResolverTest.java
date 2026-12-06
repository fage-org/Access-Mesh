package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.common.security.TenantGateProtocol;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveReq;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveResp;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 租户门禁回源客户端（T-ACCESS-167）：内部密钥直连、单租户合并并发、短超时、不缓存结果。 */
@SuppressWarnings({"unchecked", "rawtypes"})
class TenantGateResolverTest {
    private static final String PATH = TenantGateProtocol.RESOLVE_PATH;
    private static final Duration TIMEOUT = Duration.ofMillis(200);

    private final WebClient http = mock(WebClient.class);
    private final WebClient.RequestBodyUriSpec uriSpec = mock(WebClient.RequestBodyUriSpec.class);
    private final WebClient.RequestBodySpec bodySpec = mock(WebClient.RequestBodySpec.class);
    private final WebClient.RequestHeadersSpec<?> headersSpec = mock(WebClient.RequestHeadersSpec.class);
    private final WebClient.ResponseSpec responseSpec = mock(WebClient.ResponseSpec.class);
    private final TenantGateResolver resolver =
        new TenantGateResolver(http, TIMEOUT, "secret");

    @BeforeEach
    void stubFluentChain() {
        when(http.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.header(anyString(), anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any())).thenReturn(bodySpec);
        // bodyValue 的返回类型带通配符捕获，thenReturn 的泛型检查过不了，改用 doReturn
        org.mockito.Mockito.doReturn(headersSpec).when(bodySpec).bodyValue(any());
        when(headersSpec.retrieve()).thenReturn(responseSpec);
    }

    @Test
    void shouldResolveCommittedFactWithInternalSecret() {
        respond(Mono.just(new R<>(200, "success", new TenantGateResolveResp(7, "DISABLED", 8, 4), null, null)));
        StepVerifier.create(resolver.resolve(7)).expectNextMatches(state ->
            state.status() == TenantGateState.Status.DISABLED && state.gateRevision() == 4).verifyComplete();
        verify(uriSpec).uri(PATH);
        verify(bodySpec).header("X-Internal-Secret", "secret");
        verify(bodySpec).contentType(MediaType.APPLICATION_JSON);
        verify(bodySpec).bodyValue(new TenantGateResolveReq(7));
    }

    @Test
    void shouldMergeConcurrentRequestsAndNotCacheTheResult() {
        AtomicInteger calls = new AtomicInteger();
        when(responseSpec.bodyToMono(any(ParameterizedTypeReference.class))).thenAnswer(invocation -> {
            calls.incrementAndGet();
            return Mono.just(new R<>(200, "success", new TenantGateResolveResp(7, "ENABLED", 7, 3), null, null))
                .delayElement(Duration.ofMillis(80));
        });
        // 键过期瞬间同一租户的并发请求只触发一次回源
        List<TenantGateState> results = Mono.zip(resolver.resolve(7), resolver.resolve(7), resolver.resolve(7))
            .map(tuple -> List.of(tuple.getT1(), tuple.getT2(), tuple.getT3())).block();
        assertThat(results).extracting(TenantGateState::status).containsOnly(TenantGateState.Status.ENABLED);
        assertThat(calls).hasValue(1);
        // 回源结束即移除：不缓存可放行状态，下一次缺失重新回源
        StepVerifier.create(resolver.resolve(7)).expectNextCount(1).verifyComplete();
        assertThat(calls).hasValue(2);
    }

    @Test
    void shouldFailClosedWhenEndpointReportsFailureOrUnknownState() {
        respond(Mono.just(R.<TenantGateResolveResp>fail(11110, "租户不存在")));
        StepVerifier.create(resolver.resolve(7)).expectError(IllegalStateException.class).verify();
        respond(Mono.just(new R<>(200, "success", new TenantGateResolveResp(7, "UNKNOWN", 7, 3), null, null)));
        StepVerifier.create(resolver.resolve(7)).expectError(IllegalStateException.class).verify();
        respond(Mono.error(new IllegalStateException("access-service unreachable")));
        StepVerifier.create(resolver.resolve(7)).expectErrorMessage("access-service unreachable").verify();
    }

    @Test
    void shouldTimeOutWithinConfiguredBudgetAndRecoverTheMergeSlot() {
        respond(Mono.never());
        // 500ms 默认预算的机制锁：挂起的回源在配置时限内以超时失败，由门禁过滤器转 503
        StepVerifier.create(resolver.resolve(7)).expectError(TimeoutException.class).verify(Duration.ofSeconds(5));
        // 失败的回源同样从合并表移除，后续请求重新发起
        StepVerifier.create(resolver.resolve(7)).expectError(TimeoutException.class).verify(Duration.ofSeconds(5));
    }

    @Test
    void shouldRejectTimeoutOutsideBudgetAtStartup() {
        var tooLong = new TenantGateResolver(http, Duration.ofSeconds(6), "secret");
        assertThatThrownBy(tooLong::validate).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("tenant-gate-resolve-timeout");
        var zero = new TenantGateResolver(http, Duration.ZERO, "secret");
        assertThatThrownBy(zero::validate).isInstanceOf(IllegalStateException.class);
        new TenantGateResolver(http, Duration.ofSeconds(5), "secret").validate();
    }

    private void respond(Mono<R<TenantGateResolveResp>> body) {
        when(responseSpec.bodyToMono(any(ParameterizedTypeReference.class))).thenReturn(body);
    }
}
