package cn.ac.fage.accessmesh.access.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 事务锁配置绑定契约（T-ACCESS-166）：键名、默认值与非法值启动失败。
 */
class LockPropertiesBindingTest {

    /** 前端 axios 全局请求超时（frontend/src/utils/http/index.ts 的 timeout: 10000）。 */
    private static final Duration FRONTEND_REQUEST_TIMEOUT = Duration.ofMillis(10_000);

    private LockProperties bind(Map<String, Object> source) {
        Binder binder = new Binder(ConfigurationPropertySources.from(new MapPropertySource("test", source)));
        return binder.bindOrCreate("accessmesh.lock", Bindable.of(LockProperties.class));
    }

    @Test
    void noConfig_shouldUseDocumentedDefaults() {
        LockProperties properties = bind(Map.of());

        assertThat(properties.waitTimeout()).isEqualTo(Duration.ofSeconds(8));
        assertThat(properties.observe().warnWaitMs()).isEqualTo(1000L);
        assertThat(properties.observe().warnHoldMs()).isEqualTo(5000L);
    }

    @Test
    void defaultWaitTimeout_shouldStayBelowFrontendRequestTimeout() {
        // 绑定注解与紧凑构造器兜底是两处默认值，须一致，且都低于前端请求超时并留余量：
        // 同值或更长时浏览器先超时，等满锁的请求送不出「请稍后重试」（claude 外评 P2-1）
        assertThat(bind(Map.of()).waitTimeout())
            .isEqualTo(new LockProperties(null, null).waitTimeout())
            .isLessThan(FRONTEND_REQUEST_TIMEOUT);
    }

    @Test
    void configuredValues_shouldOverrideDefaults() {
        LockProperties properties = bind(Map.of(
            "accessmesh.lock.wait-timeout", "15s",
            "accessmesh.lock.observe.warn-wait-ms", "250",
            "accessmesh.lock.observe.warn-hold-ms", "0"));

        assertThat(properties.waitTimeout()).isEqualTo(Duration.ofSeconds(15));
        assertThat(properties.observe().warnWaitMs()).isEqualTo(250L);
        assertThat(properties.observe().warnHoldMs()).isZero();
    }

    @Test
    void partialObserveConfig_shouldKeepTheOtherThresholdDefault() {
        LockProperties properties = bind(Map.of("accessmesh.lock.observe.warn-hold-ms", "8000"));

        assertThat(properties.observe().warnWaitMs()).isEqualTo(1000L);
        assertThat(properties.observe().warnHoldMs()).isEqualTo(8000L);
    }

    @Test
    void nonPositiveWaitTimeout_shouldFailBinding() {
        assertThatThrownBy(() -> bind(Map.of("accessmesh.lock.wait-timeout", "0s")))
            .isInstanceOf(BindException.class)
            .rootCause().hasMessageContaining("事务锁等待上限必须为正数");
    }

    @Test
    void negativeObserveThreshold_shouldFailBinding() {
        assertThatThrownBy(() -> bind(Map.of("accessmesh.lock.observe.warn-wait-ms", "-1")))
            .isInstanceOf(BindException.class)
            .rootCause().hasMessageContaining("锁耗时观测阈值不可为负数");
    }
}
