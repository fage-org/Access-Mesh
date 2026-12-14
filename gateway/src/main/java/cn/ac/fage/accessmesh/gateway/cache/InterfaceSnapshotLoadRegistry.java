package cn.ac.fage.accessmesh.gateway.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.MonoSink;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 准入快照回源的 in-flight 去重登记（T-ACCESS-181：随订阅方取消）。
 * <p>
 * 同一个键上的并发回源只发一次上游请求，结果分发给全部等待者。等待者全部取消（如下游 5 秒截止超时）
 * 时<b>立即取消上游并移出登记</b>：原先的 {@code Mono.cache()} 在订阅数归零时不向上游传递取消，
 * HTTP 调用会继续跑到自己的超时，晚到的超时告警串到别的请求上（T-ACCESS-177 遗留）。
 * </p>
 * <p>
 * 上游终止后先向等待者分发结果、再移出登记：分发过程包含等待者写缓存，这期间到达的新等待者
 * 直接重放同一结果，不会重复回源。
 * </p>
 *
 * @param <K> 缓存键
 * @param <T> 快照类型
 */
public class InterfaceSnapshotLoadRegistry<K, T> {

    private static final Logger log = LoggerFactory.getLogger(InterfaceSnapshotLoadRegistry.class);

    private final ConcurrentHashMap<K, InFlight<T>> inFlight = new ConcurrentHashMap<>();

    /**
     * 加入键上的在途加载；没有在途加载时由本次订阅发起。
     *
     * @param cacheKey 缓存键
     * @param loader   上游加载（仅在发起在途加载时调用一次）
     * @return 与其他等待者共享同一次上游加载的 Mono
     */
    public Mono<T> load(K cacheKey, Supplier<Mono<T>> loader) {
        return Mono.create(sink -> join(cacheKey, loader, sink));
    }

    /** 在途加载的键（失效器据此把尚未写入缓存的键一并标记）。 */
    public Set<K> keys() {
        return Set.copyOf(inFlight.keySet());
    }

    private void join(K cacheKey, Supplier<Mono<T>> loader, MonoSink<T> sink) {
        InFlight<T> entry = inFlight.computeIfAbsent(cacheKey, InFlight::new);
        switch (entry.attach(sink, this::finished)) {
            case START -> entry.start(loader);
            // 旧登记已被全部等待者作废、尚未移出：换一张新登记重新加入
            case ABANDONED -> {
                inFlight.compute(cacheKey, (key, existing) -> existing == entry ? new InFlight<>(key) : existing);
                join(cacheKey, loader, sink);
            }
            case JOINED, REPLAYED -> {
                // 已有在途加载，或正在分发结果：等待/重放即可
            }
        }
    }

    private void finished(InFlight<T> entry) {
        inFlight.remove(entry.cacheKey, entry);
    }

    private enum Attach { START, JOINED, REPLAYED, ABANDONED }

    /** 一次在途加载的登记：首个等待者发起上游，最后一个等待者离开时作废。 */
    private static final class InFlight<T> {

        private final Object cacheKey;
        /** 等待者；{@code finished} 置位后清空。 */
        private final List<MonoSink<T>> waiters = new ArrayList<>();
        /** 终止后保留到分发完毕：分发期间到达的等待者直接重放。 */
        private Consumer<MonoSink<T>> outcome;
        private Consumer<InFlight<T>> onFinished;
        private Disposable upstream;
        private boolean started;
        private boolean finished;

        InFlight(Object cacheKey) {
            this.cacheKey = cacheKey;
        }

        Attach attach(MonoSink<T> sink, Consumer<InFlight<T>> onFinished) {
            Consumer<MonoSink<T>> replay = null;
            synchronized (this) {
                this.onFinished = onFinished;
                if (finished) {
                    if (outcome == null) {
                        return Attach.ABANDONED;
                    }
                    replay = outcome;
                } else {
                    waiters.add(sink);
                    // Reactor 对已取消的订阅立即执行 onCancel 登记，这里不存在「先取消后登记」的空窗
                    sink.onCancel(() -> detach(sink));
                    if (started) {
                        return Attach.JOINED;
                    }
                    started = true;
                    return Attach.START;
                }
            }
            replay.accept(sink);
            return Attach.REPLAYED;
        }

        /** 等待者取消。最后一个等待者离开时作废本次加载：在途登记移出，上游取消。 */
        private void detach(MonoSink<T> sink) {
            Disposable toDispose = null;
            Consumer<InFlight<T>> onFinished = null;
            synchronized (this) {
                if (finished || !waiters.remove(sink) || !waiters.isEmpty()) {
                    return;
                }
                finished = true;
                toDispose = upstream;
                onFinished = this.onFinished;
            }
            if (onFinished != null) {
                onFinished.accept(this);
            }
            if (toDispose != null) {
                toDispose.dispose();
            }
        }

        void start(Supplier<Mono<T>> loader) {
            synchronized (this) {
                if (finished) {
                    // 上游发起之前等待者已全部取消
                    return;
                }
            }
            Disposable subscription = Mono.defer(loader).subscribe(
                value -> finish(sink -> sink.success(value), true),
                error -> finish(sink -> sink.error(error), false),
                () -> finish(MonoSink::success, true));
            boolean abandoned;
            synchronized (this) {
                upstream = subscription;
                // 上游发起期间等待者全部取消：那时 upstream 尚未赋值，这里补一次取消
                abandoned = finished;
            }
            if (abandoned) {
                subscription.dispose();
            }
        }

        /**
         * 上游终止：把结果分发给全部等待者，然后移出登记。已作废的登记丢弃晚到结果。
         * <p>
         * 成功与空完成可重放；失败不重放——等待者收到错误后当场重试时必须发起新的加载，
         * 重放同一个错误会把重试机会耗掉。
         * </p>
         */
        private void finish(Consumer<MonoSink<T>> result, boolean replayable) {
            List<MonoSink<T>> toNotify;
            Consumer<InFlight<T>> onFinished;
            synchronized (this) {
                if (finished) {
                    return;
                }
                finished = true;
                outcome = replayable ? result : null;
                toNotify = new ArrayList<>(waiters);
                waiters.clear();
                onFinished = this.onFinished;
            }
            for (MonoSink<T> waiter : toNotify) {
                try {
                    result.accept(waiter);
                } catch (RuntimeException e) {
                    // 一个等待者的下游异常不影响其余等待者收到结果
                    log.warn("Failed to deliver in-flight admission snapshot load (key={})", cacheKey, e);
                }
            }
            if (onFinished != null) {
                onFinished.accept(this);
            }
        }
    }
}
