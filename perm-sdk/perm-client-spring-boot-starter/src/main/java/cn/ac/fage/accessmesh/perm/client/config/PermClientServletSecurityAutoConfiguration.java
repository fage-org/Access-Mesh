package cn.ac.fage.accessmesh.perm.client.config;

import cn.ac.fage.accessmesh.perm.client.security.GatewaySignatureFilter;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/** Servlet 服务引入即获得身份头验签；非 Servlet 应用不注册过滤器。 */
@AutoConfiguration
@ConditionalOnClass(name = {"jakarta.servlet.Filter", "org.springframework.web.filter.OncePerRequestFilter"})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "perm.client.enabled", havingValue = "true", matchIfMissing = true)
public class PermClientServletSecurityAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(GatewaySignatureFilter.class)
    public GatewaySignatureFilter gatewaySignatureFilter(
            // public-keys：kid=<公钥> 逗号分隔的公钥清单，与 Gateway 的私钥配对；
            // target-service：本服务编码，须与 Gateway 路由元数据 serviceCode 一致（公钥已配置时必填）
            @Value("${perm.client.signature.public-keys:${ACCESSMESH_SIGNATURE_PUBLIC_KEYS:}}") String publicKeys,
            @Value("${perm.client.signature.target-service:}") String targetService,
            ObjectMapper objectMapper) {
        return new GatewaySignatureFilter(publicKeys, targetService, objectMapper);
    }
}
