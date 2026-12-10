package cn.ac.fage.accessmesh.gateway.config;

import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/** 网关本地 CEL 条件求值装配（T-ACCESS-176）：仅装配共享运行时，条件时区由准入快照单源下发。 */
class GatewayConditionConfigurationTest {

    private final ApplicationContextRunner runner =
        new ApplicationContextRunner().withUserConfiguration(GatewayConditionConfiguration.class);

    @Test
    void should_registerSharedCelRuntime_withoutDuplicateTimezoneBean() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CelConditionRuntime.class)).isNotNull();
            assertThat(context.getBeansOfType(ZoneId.class)).isEmpty();
        });
    }
}
