package cn.ac.fage.accessmesh.access.infrastructure;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 装配事务锁（T-ACCESS-166）：配置（等待上限与耗时观测阈值，可被 Nacos 覆盖）与耗时观测支撑。
 * {@link LockObserveSupport} 构造器为包私有、需注入单调时钟，故在此装配而非组件扫描。
 */
@Configuration
@EnableConfigurationProperties(LockProperties.class)
public class LockConfiguration {

    @Bean
    public LockObserveSupport lockObserveSupport(LockProperties properties) {
        return new LockObserveSupport(properties.observe(), System::nanoTime);
    }
}
