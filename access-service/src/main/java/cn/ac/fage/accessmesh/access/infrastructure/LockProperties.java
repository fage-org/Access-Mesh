package cn.ac.fage.accessmesh.access.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 事务锁配置（T-ACCESS-166）。
 * <p>
 * {@code wait-timeout}：树写锁等待竞争锁的上限，按<b>每把锁</b>各计一次；等待耗尽按并发繁忙拒绝
 * （HTTP 409 + 11114）。默认 8s 须低于前端请求超时（10s）并留出余量，等满一把锁的请求才能把
 * 「请稍后重试」送到浏览器——与前端超时同值或更长时浏览器必然先超时。同一事务串行取多把树锁的
 * 入口不共享预算，最坏累计为该值的 N 倍（组织写取 3 把，角色同步、角色删除与类型定义删除取 2 把）。
 * {@code observe.warn-wait-ms} / {@code warn-hold-ms}：锁等待/持锁耗时观测的告警阈值，
 * 达到阈值输出 WARN、否则 DEBUG，0 表示该项不告警。
 * </p>
 */
@ConfigurationProperties("accessmesh.lock")
public record LockProperties(@DefaultValue("8s") Duration waitTimeout, Observe observe) {

    public LockProperties {
        waitTimeout = waitTimeout == null ? Duration.ofSeconds(8) : waitTimeout;
        observe = observe == null ? new Observe(1000, 5000) : observe;
        if (waitTimeout.toMillis() <= 0) {
            throw new IllegalArgumentException("事务锁等待上限必须为正数");
        }
    }

    /** 锁耗时观测阈值（毫秒；0 表示该项不告警）。 */
    public record Observe(@DefaultValue("1000") long warnWaitMs, @DefaultValue("5000") long warnHoldMs) {

        public Observe {
            if (warnWaitMs < 0 || warnHoldMs < 0) {
                throw new IllegalArgumentException("锁耗时观测阈值不可为负数");
            }
        }
    }
}
