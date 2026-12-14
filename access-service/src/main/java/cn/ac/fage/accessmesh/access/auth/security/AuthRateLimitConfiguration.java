package cn.ac.fage.accessmesh.access.auth.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 登记认证限流参数 {@link AuthRateLimitProperties}：取值不合法或键名拼错时拒绝启动。 */
@Configuration
@EnableConfigurationProperties(AuthRateLimitProperties.class)
public class AuthRateLimitConfiguration {
}
