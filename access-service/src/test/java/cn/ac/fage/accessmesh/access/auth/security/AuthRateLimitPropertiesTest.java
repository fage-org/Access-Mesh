package cn.ac.fage.accessmesh.access.auth.security;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 认证限流参数绑定（T-ACCESS-182）：默认值、部分覆盖合并与非法配置拒绝启动。
 * <p>
 * 经 {@code @EnableConfigurationProperties} 的真实绑定通道装配（只起一个裸 Spring 上下文，不起应用）。
 * 锁住三件事：未配置时每个场景每个维度都有默认配额；只覆盖一个叶子时同场景另一维度与其它场景保持默认
 * （部分覆盖不得静默删掉一个维度）；配额/窗口超出取值范围或键名拼错时启动失败，不留无限流的可运行形态。
 * </p>
 */
class AuthRateLimitPropertiesTest {

    private static final String PREFIX = "access.auth.rate-limit";

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthRateLimitProperties.class)
    static class Binding {
    }

    private static ApplicationContextRunner contextWith(Map<String, Object> properties) {
        return new ApplicationContextRunner()
            .withInitializer(context -> context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", properties)))
            .withUserConfiguration(Binding.class);
    }

    private static AuthRateLimitProperties bind(Map<String, Object> properties) {
        AtomicReference<AuthRateLimitProperties> bound = new AtomicReference<>();
        contextWith(properties).run(context -> {
            assertThat(context).hasNotFailed();
            bound.set(context.getBean(AuthRateLimitProperties.class));
        });
        return bound.get();
    }

    private static AuthRateLimitProperties.Quota quota(long limit, long windowSeconds) {
        return new AuthRateLimitProperties.Quota(limit, Duration.ofSeconds(windowSeconds));
    }

    private static void assertStartupFailsWith(Map<String, Object> properties, String expectedFragment) {
        contextWith(properties).run(context -> {
            assertThat(context).hasFailed();
            // 异常链上任意一环点名出错的配置键即可：绑定失败的包装层在外，取值校验的说明在里
            List<String> messages = new ArrayList<>();
            for (Throwable cause = context.getStartupFailure(); cause != null; cause = cause.getCause()) {
                messages.add(String.valueOf(cause.getMessage()));
            }
            assertThat(messages).anySatisfy(message -> assertThat(message).contains(expectedFragment));
        });
    }

    @Test
    void shouldApplyDefaultsForEverySceneAndDimension_whenNothingIsConfigured() {
        AuthRateLimitProperties properties = bind(Map.of());

        assertThat(properties.captcha()).isEqualTo(quota(600, 60));
        assertThat(properties.tenantLogin()).isEqualTo(new AuthRateLimitProperties.Dimensions(
            quota(300, 60), quota(20, 60)));
        assertThat(properties.platformLogin()).isEqualTo(new AuthRateLimitProperties.Dimensions(
            quota(60, 60), quota(20, 60)));
        assertThat(properties.oauth2Token()).isEqualTo(new AuthRateLimitProperties.Dimensions(
            quota(300, 60), quota(600, 60)));
    }

    @Test
    void shouldMergeLeafOverrideAndKeepTheOtherDimensionAndScenes_whenOnlyOneLeafIsConfigured() {
        AuthRateLimitProperties properties = bind(Map.of(
            PREFIX + ".tenant-login.ip.limit", "5",
            PREFIX + ".tenant-login.ip.window", "2s"));

        assertThat(properties.tenantLogin()).isEqualTo(new AuthRateLimitProperties.Dimensions(
            quota(5, 2), quota(20, 60)));
        assertThat(properties.captcha()).isEqualTo(quota(600, 60));
        assertThat(properties.platformLogin()).isEqualTo(new AuthRateLimitProperties.Dimensions(
            quota(60, 60), quota(20, 60)));
        assertThat(properties.oauth2Token()).isEqualTo(new AuthRateLimitProperties.Dimensions(
            quota(300, 60), quota(600, 60)));
    }

    @Test
    void shouldKeepTheDefaultWindow_whenOnlyTheLimitOfAQuotaIsConfigured() {
        AuthRateLimitProperties properties = bind(Map.of(PREFIX + ".captcha.limit", "7"));

        assertThat(properties.captcha()).isEqualTo(quota(7, 60));
    }

    @Test
    void shouldRejectStartup_whenLimitIsBelowOne() {
        assertStartupFailsWith(Map.of(PREFIX + ".platform-login.subject.limit", "0"),
            "platform-login.subject.limit");
    }

    @Test
    void shouldRejectStartup_whenWindowIsShorterThanOneSecond() {
        assertStartupFailsWith(Map.of(PREFIX + ".captcha.window", "500ms"), "captcha.window");
    }

    @Test
    void shouldRejectStartup_whenLimitIsAboveTheMaximum() {
        // 每次放行写一个 ZSET 元素：配额越大单键越大（20,000 次约 2.5 MB），超出上限在启动时拒绝
        assertStartupFailsWith(Map.of(PREFIX + ".platform-login.ip.limit", "20001"),
            "platform-login.ip.limit");
    }

    @Test
    void shouldRejectStartup_whenWindowIsAboveTheMaximum() {
        // 写成几天的窗口会让账号一次触限后等数天：超出 24 小时在启动时拒绝
        assertStartupFailsWith(Map.of(PREFIX + ".tenant-login.ip.window", "86401s"),
            "tenant-login.ip.window");
    }

    @Test
    void shouldBindValuesAtTheUpperBoundary() {
        // 上限含端点：恰好 20,000 次与 24 小时是合法配置
        AuthRateLimitProperties properties = bind(Map.of(
            PREFIX + ".tenant-login.ip.limit", "20000",
            PREFIX + ".tenant-login.ip.window", "86400s"));

        assertThat(properties.tenantLogin().ip()).isEqualTo(quota(20_000, 86_400));
    }

    @Test
    void shouldBindABareWindowNumberAsMilliseconds() {
        // 部署基线写明 window 须带单位：裸数字按毫秒绑定，60 即 60ms，低于窗口下限
        assertStartupFailsWith(Map.of(PREFIX + ".captcha.window", "60"), "captcha.window");
    }

    @Test
    void shouldRejectStartup_whenAKeyUnderThePrefixIsUnknown() {
        // 键名拼错不得静默回落默认（拼写错误的覆盖等于没配）
        Map<String, Object> typo = new HashMap<>();
        typo.put(PREFIX + ".tenant-login.subject.limitt", "3");
        assertStartupFailsWith(typo, "tenant-login.subject.limitt");
    }
}
