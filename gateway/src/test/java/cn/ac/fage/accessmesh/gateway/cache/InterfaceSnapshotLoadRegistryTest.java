package cn.ac.fage.accessmesh.gateway.cache;

import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 准入快照回源的单飞去重登记（T-ACCESS-181）：同键并发回源只发一次上游；等待者全部取消时上游随之取消。
 */
class InterfaceSnapshotLoadRegistryTest {

    private final InterfaceSnapshotLoadRegistry<String, String> registry = new InterfaceSnapshotLoadRegistry<>();

    /** 失败不重放：等待者收到错误后当场重试，必须发起新的加载而不是再拿回同一个错误。 */
    @Test
    void shouldStartFreshLoadWhenDownstreamRetriesAfterTerminalSignal() {
        AtomicInteger calls = new AtomicInteger();
        Supplier<Mono<String>> loader = () -> calls.incrementAndGet() == 1
            ? Mono.error(new RetryableLoadException())
            : Mono.just("snapshot");

        String result = registry.load("key-1", loader)
            .onErrorResume(RetryableLoadException.class, e -> registry.load("key-1", loader))
            .block(Duration.ofSeconds(5));

        assertThat(result).isEqualTo("snapshot");
        assertThat(calls).hasValue(2);
        assertThat(registry.keys()).isEmpty();
    }

    @Test
    void concurrentSubscribersShareOneUpstreamCall() {
        AtomicInteger loads = new AtomicInteger();
        Sinks.One<String> upstream = Sinks.one();
        Supplier<Mono<String>> loader = () -> {
            loads.incrementAndGet();
            return upstream.asMono();
        };
        Mono<String> shared = registry.load("key-1", loader);
        AtomicReference<String> first = new AtomicReference<>();
        AtomicReference<String> second = new AtomicReference<>();
        shared.subscribe(first::set);
        shared.subscribe(second::set);

        assertThat(loads.get()).isEqualTo(1);
        assertThat(registry.keys()).containsExactly("key-1");

        upstream.tryEmitValue("snapshot");

        assertThat(first.get()).isEqualTo("snapshot");
        assertThat(second.get()).isEqualTo("snapshot");
        assertThat(registry.keys()).isEmpty();
    }

    /**
     * 全部等待者取消（如下游 5 秒截止超时）后，在途加载随之上游取消并移出登记。
     * 原实现的 {@code Mono.cache()} 在订阅数归零时不向上游传递取消：HTTP 调用继续跑到自己的超时，
     * 晚到的超时告警会串到别的请求/用例上（T-ACCESS-177 遗留，旧实现下本用例失败）。
     */
    @Test
    void cancellingTheLastWaiterCancelsTheUpstreamLoadAndDropsTheEntry() {
        AtomicInteger upstreamCancelled = new AtomicInteger();
        Supplier<Mono<String>> loader = () -> Mono.<String>never().doOnCancel(upstreamCancelled::incrementAndGet);

        Disposable subscription = registry.load("key-1", loader).subscribe();
        assertThat(registry.keys()).containsExactly("key-1");

        subscription.dispose();

        assertThat(upstreamCancelled.get()).isEqualTo(1);
        assertThat(registry.keys()).isEmpty();
    }

    @Test
    void cancellingOneWaiterKeepsTheSharedLoadForTheOthers() {
        AtomicInteger loads = new AtomicInteger();
        Sinks.One<String> upstream = Sinks.one();
        Supplier<Mono<String>> loader = () -> {
            loads.incrementAndGet();
            return upstream.asMono();
        };
        Mono<String> shared = registry.load("key-1", loader);
        Disposable first = shared.subscribe();
        AtomicReference<String> second = new AtomicReference<>();
        shared.subscribe(second::set);

        first.dispose();

        // 仍有等待者：上游继续、登记保留
        assertThat(registry.keys()).containsExactly("key-1");
        upstream.tryEmitValue("snapshot");
        assertThat(second.get()).isEqualTo("snapshot");
        assertThat(loads.get()).isEqualTo(1);
        assertThat(registry.keys()).isEmpty();
    }

    /** 作废的登记不能被后来的请求复用（否则它会等一个永远不会发出的结果）。 */
    @Test
    void aRequestArrivingAfterAllWaitersCancelledStartsAFreshLoad() {
        AtomicInteger loads = new AtomicInteger();
        Supplier<Mono<String>> loader = () -> Mono.just("snapshot-" + loads.incrementAndGet());

        registry.load("key-1", loader).subscribe().dispose();

        assertThat(registry.load("key-1", loader).block(Duration.ofSeconds(5))).isEqualTo("snapshot-2");
        assertThat(loads.get()).isEqualTo(2);
        assertThat(registry.keys()).isEmpty();
    }

    /** 结果分发期间（等待者正在写缓存）到达的新等待者直接拿同一结果，不重复回源。 */
    @Test
    void lateJoinerDuringDeliveryReceivesTheSameResultWithoutASecondLoad() {
        AtomicInteger loads = new AtomicInteger();
        Supplier<Mono<String>> loader = () -> Mono.just("snapshot-" + loads.incrementAndGet());
        Mono<String> shared = registry.load("key-1", loader);
        AtomicReference<String> late = new AtomicReference<>();

        // 第一个等待者的下游处理尚未返回时，第二个请求加入同一个键
        String first = shared.doOnNext(value -> late.set(shared.block(Duration.ofSeconds(5))))
            .block(Duration.ofSeconds(5));

        assertThat(first).isEqualTo("snapshot-1");
        assertThat(late.get()).isEqualTo("snapshot-1");
        assertThat(loads.get()).isEqualTo(1);
        assertThat(registry.keys()).isEmpty();
    }

    @Test
    void emptyCompletionReachesEveryWaiterAndFreesTheEntry() {
        Supplier<Mono<String>> loader = Mono::empty;

        assertThat(registry.load("key-1", loader).hasElement().block(Duration.ofSeconds(5))).isFalse();
        assertThat(registry.load("key-1", loader).hasElement().block(Duration.ofSeconds(5))).isFalse();
        assertThat(registry.keys()).isEmpty();
    }

    private static class RetryableLoadException extends RuntimeException {
    }
}
