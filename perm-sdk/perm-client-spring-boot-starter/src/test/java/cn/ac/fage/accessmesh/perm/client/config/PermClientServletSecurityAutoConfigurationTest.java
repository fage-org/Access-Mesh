package cn.ac.fage.accessmesh.perm.client.config;

import cn.ac.fage.accessmesh.perm.client.security.GatewaySignatureFilter;
import cn.ac.fage.accessmesh.perm.client.support.TestSigningKeys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import jakarta.servlet.FilterChain;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.ClassUtils;

import java.time.Clock;
import java.time.Duration;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PermClientServletSecurityAutoConfigurationTest {
    /** 运行期生成的测试密钥对：公钥进验签清单。 */
    private static final TestSigningKeys KEYS = TestSigningKeys.generate();

    private static AutoConfigurations publishedConfigurations() {
        ClassLoader loader = PermClientServletSecurityAutoConfigurationTest.class.getClassLoader();
        Class<?>[] published = StreamSupport.stream(ImportCandidates.load(AutoConfiguration.class, loader).spliterator(), false)
            .filter(name -> name.startsWith("cn.ac.fage.accessmesh.perm.client.config."))
            .map(name -> ClassUtils.resolveClassName(name, loader)).toArray(Class<?>[]::new);
        return AutoConfigurations.of(published);
    }

    /** 验签配置齐全：公钥清单 + 本服务标识。 */
    private static String[] verificationConfigured() {
        return new String[] {
            "perm.client.signature.public-keys=" + KEYS.publicKeys(),
            "perm.client.signature.target-service=" + TestSigningKeys.TARGET_SERVICE};
    }

    private WebApplicationContextRunner web() {
        return new WebApplicationContextRunner()
            .withConfiguration(publishedConfigurations())
            .withConfiguration(AutoConfigurations.of(FeignAutoConfiguration.class))
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("spring.cloud.openfeign.client.config.access-service.url=http://localhost:9999");
    }

    @Test
    void servletStarterRegistersSignatureFilterByDefault() {
        web().withPropertyValues(verificationConfigured()).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(GatewaySignatureFilter.class);
            // 无发现客户端/loadbalancer Bean；标准 URL 配置仍可创建真实 Feign 代理。
            assertThat(context.getBean(cn.ac.fage.accessmesh.perm.client.feign.PermissionFeignClient.class)).isNotNull();
        });
    }

    @Test
    void signatureFilterIsRegisteredEvenWhenPublicKeysAreNotConfigured() {
        // 未配置公钥：过滤器照常注册，对携带身份头的请求 fail-closed 拒绝（T-ACCESS-180）
        web().run(context -> assertThat(context).hasNotFailed().hasSingleBean(GatewaySignatureFilter.class));
    }

    @Test
    void publicKeysWithoutTargetServiceFailsStartup() {
        // 公钥已配置说明要验签；此时缺本服务标识属于配置不完整，启动失败而不是逐请求拒绝
        web().withPropertyValues("perm.client.signature.public-keys=" + KEYS.publicKeys())
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void lifetimeCeilingIsProtocolConstantAndNotConfiguration() throws Exception {
        // 可接受的有效期上限是协议常量（300 秒），不提供配置：配置里写这个键不起作用，60 秒的凭证照常放行
        web().withPropertyValues(verificationConfigured())
            .withPropertyValues("perm.client.signature.max-ttl-seconds=1")
            .run(context -> {
                GatewaySignatureFilter filter = context.getBean(GatewaySignatureFilter.class);
                String path = "/api/example/demo/hello";
                GatewayIdentitySigner.Issued issued = new GatewayIdentitySigner(KEYS.keyId, KEYS.privateKey(),
                    Duration.ofSeconds(60), Clock.systemUTC())
                    .issue("1", "42", "LOCAL_USER", TestSigningKeys.TARGET_SERVICE, "POST",
                        RequestPathUtil.normalizedPath(path), "");
                MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
                request.addHeader(GatewayIdentityCredential.HEADER_TENANT_ID, "1");
                request.addHeader(GatewayIdentityCredential.HEADER_USER_ID, "42");
                request.addHeader(GatewayIdentityCredential.HEADER_SUBJECT_TYPE, "LOCAL_USER");
                request.addHeader(GatewayIdentityCredential.HEADER_KEY_ID, issued.keyId());
                request.addHeader(GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(issued.expiresAt()));
                request.addHeader(GatewayIdentityCredential.HEADER_SIGNATURE, issued.signature());
                FilterChain chain = mock(FilterChain.class);
                MockHttpServletResponse response = new MockHttpServletResponse();

                filter.doFilter(request, response, chain);

                verify(chain).doFilter(request, response);
            });
    }

    @Test
    void explicitDisableDoesNotRegisterFilter() {
        web().withPropertyValues("perm.client.enabled=false")
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(GatewaySignatureFilter.class));
    }

    @Test
    void nonWebConsumerDoesNotRequireServletFilter() {
        new ApplicationContextRunner().withConfiguration(publishedConfigurations())
            .withConfiguration(AutoConfigurations.of(FeignAutoConfiguration.class))
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(GatewaySignatureFilter.class));
    }
}
