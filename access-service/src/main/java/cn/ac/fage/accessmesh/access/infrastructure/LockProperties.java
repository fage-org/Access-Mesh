package cn.ac.fage.accessmesh.access.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 事务锁配置（T-ACCESS-166，阶段一评审加固：事务级共享等待预算 + 主体锁 PG lock_timeout）。
 * <p>
 * {@code wait-timeout}：同一事务内所有事务锁（树写锁与主体锁）共享的等待总预算；预算耗尽按并发繁忙拒绝
 * （HTTP 409 + 11114）。默认 8s 须低于前端请求超时（10s）并留出余量，即使串行获取多把锁也不会累计超过
 * 浏览器超时上限。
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
