package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 装配共享租户门禁适配器：记录存活时间取自 {@link TenantGateProperties}，取值不合法时拒绝启动。 */
@Configuration
public class TenantGateConfiguration {

    @Bean
    public RedisTenantGateStore tenantGateStore(StringRedisTemplate redis, TenantGateProperties properties) {
        properties.validate();
        return new RedisTenantGateStore(redis, properties.getTtl());
    }
}
