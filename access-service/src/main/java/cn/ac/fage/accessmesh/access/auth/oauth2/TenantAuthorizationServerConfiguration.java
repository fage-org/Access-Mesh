package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.PublicClientAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2ErrorAuthenticationFailureHandler;
import org.springframework.security.oauth2.server.authorization.web.authentication.PublicClientAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.header.writers.CacheControlHeadersWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * 标准 OAuth2/OIDC 协议面的装配（T-ACCESS-183）。
 * <p>
 * 协议面只接管 {@code /oauth2/**}：单独一条 {@link SecurityFilterChain}，不带租户段的 {@code /api/access/**}、
 * {@code /internal/**}、{@code /actuator/**} 不经过它，既有的 MVC 拦截器链不受影响。
 * </p>
 * <p>
 * 端点路径相对租户路径 {@code /oauth2/{tenantCode}}（Issuer 即对外地址加租户路径）。请求先由
 * {@link TenantPathContextFilter} 校验路径形态与租户状态，所以框架端点上的 {@code *} 只会匹配到合法的租户编码。
 * </p>
 * <p>
 * 协议面无会话：不创建 Servlet 会话、不保存请求缓存；浏览器会话由 Sa-Token 承载，经
 * {@link TenantAuthenticationBridge} 在授权端点上换成认证结果。Bearer 访问令牌只在 userinfo 端点被接受——
 * 授权端点只认浏览器会话，持有访问令牌不能替用户发起新的授权。
 * </p>
 * <p>
 * 状态无法判定（门禁、撤销黑名单或存储读不到可信结果、等锁超时）在全协议面上应答一致：HTTP 503 +
 * {@code temporarily_unavailable}。协议入口与 userinfo 的应答由入口过滤器写出，令牌、自省、撤销端点由
 * {@link TenantProtocolErrorHandler} 把框架固定的 400 改成 503。
 * </p>
 */
// 协议面依赖 Servlet 过滤器链，只在 Servlet Web 应用里装配
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(OAuth2ServerProperties.class)
public class TenantAuthorizationServerConfiguration {

    /** ID 令牌与访问令牌的签名算法：平台内固定，不按客户端配置。 */
    static final String ID_TOKEN_SIGNING_ALGORITHM = SignatureAlgorithm.RS256.getName();

    /** 唯一接受的 PKCE 挑战方式。 */
    static final String PKCE_CHALLENGE_METHOD = "S256";

    private static final RequestMatcher USERINFO_ENDPOINT =
            PathPatternRequestMatcher.withDefaults().matcher("/oauth2/*/userinfo");

    /** 端点全部相对租户路径；不带端点时框架默认落在 {@code /oauth2} 下，会与租户段冲突。 */
    @Bean
    AuthorizationServerSettings oauth2AuthorizationServerSettings() {
        return AuthorizationServerSettings.builder()
                .multipleIssuersAllowed(true)
                .authorizationEndpoint("/authorize")
                .tokenEndpoint("/token")
                .tokenIntrospectionEndpoint("/introspect")
                .tokenRevocationEndpoint("/revoke")
                .jwkSetEndpoint("/jwks")
                .oidcUserInfoEndpoint("/userinfo")
                .build();
    }

    @Bean
    TenantRegisteredClientRepository oauth2RegisteredClientRepository(OAuth2ClientDomainService clients) {
        return new TenantRegisteredClientRepository(clients);
    }

    @Bean
    OAuth2TokenBlacklist oauth2TokenBlacklist(StringRedisTemplate redis) {
        return new OAuth2TokenBlacklist(redis);
    }

    /**
     * 授权记录持久化到 PostgreSQL，多实例一致；授权码与刷新令牌的单次消费靠行锁事务保证。
     * 授权服务器按框架的 {@code OAuth2AuthorizationService} 类型查找这个实现。
     */
    @Bean
    TenantOAuth2AuthorizationService oauth2AuthorizationService(SqlSessionFactory sqlSessionFactory,
            TenantRegisteredClientRepository registeredClients, UserDomainService users,
            OAuth2TokenBlacklist blacklist) {
        return new TenantOAuth2AuthorizationService(protocolJdbc(sqlSessionFactory), registeredClients, users,
                blacklist);
    }

    /** 用户对客户端的同意范围按「客户端 + 用户」持久化，之后同一组合不超出已同意范围时不再询问。 */
    @Bean
    OAuth2AuthorizationConsentService oauth2AuthorizationConsentService(SqlSessionFactory sqlSessionFactory,
            RegisteredClientRepository registeredClients) {
        return new JdbcOAuth2AuthorizationConsentService(protocolJdbc(sqlSessionFactory), registeredClients);
    }

    @Bean
    AuthorizationRowLock oauth2AuthorizationRowLock(TenantOAuth2AuthorizationService authorizations,
            PlatformTransactionManager transactionManager) {
        return new AuthorizationRowLock(authorizations, transactionManager);
    }

    /**
     * 协议面的 JDBC：挂在 MyBatis 的数据源上。授权码兑换、刷新与撤销在应用事务里先锁授权记录行再读写，
     * 事务内还会经领域服务走 MyBatis 读客户端与用户，JDBC 必须与 MyBatis 落在同一条连接上，行锁才护得住
     * 后续读写。语句超时即等锁上限：这些读写正常毫秒级完成，超时只可能是等行锁。
     */
    private static JdbcOperations protocolJdbc(SqlSessionFactory sqlSessionFactory) {
        DataSource mybatisDataSource = sqlSessionFactory.getConfiguration().getEnvironment().getDataSource();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(mybatisDataSource);
        jdbcTemplate.setQueryTimeout(AuthorizationRowLock.WAIT_SECONDS);
        return jdbcTemplate;
    }

    @Bean
    OAuth2AuthorizationStateValidator oauth2AuthorizationStateValidator(TenantAccessGuard accessGuard,
            UserDomainService users, TenantRegisteredClientRepository registeredClients, OAuth2TokenBlacklist blacklist) {
        return new OAuth2AuthorizationStateValidator(accessGuard, users, registeredClients, blacklist);
    }

    /** 全部密钥的公钥都进入 JWKS，只有当前密钥用于签发；私钥不落库，启动时从配置读取一次。 */
    @Bean
    JWKSource<SecurityContext> oauth2SigningJwkSource(OAuth2ServerProperties properties) {
        return OAuth2SigningKeys.jwkSource(properties.signing());
    }

    /** 授权服务器按类型取客户端密钥的编码器。 */
    @Bean
    PasswordEncoder oauth2ClientSecretEncoder() {
        return new ClientSecretPasswordEncoder();
    }

    @Bean
    SecurityFilterChain oauth2ProtocolSecurityFilterChain(HttpSecurity http, OAuth2ServerProperties properties,
            AuthorizationServerSettings settings, JWKSource<SecurityContext> jwkSource,
            TenantRegisteredClientRepository registeredClients, TenantOAuth2AuthorizationService authorizations,
            OAuth2AuthorizationConsentService consents, OAuth2AuthorizationStateValidator states,
            OAuth2TokenBlacklist blacklist, AuthorizationRowLock rowLock, TenantDomainService tenants,
            TenantAccessGuard accessGuard, UserDomainService users, AuthRateLimiter rateLimiter,
            ObjectProvider<TenantAuthenticationBridge> bridges) throws Exception {
        // 只验签与有效期；租户归属与当前状态在 TenantAwareJwtDecoder 里核对
        JwtDecoder signatureDecoder = NimbusJwtDecoder.withJwkSource(jwkSource)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        TenantAuthenticationBridge bridge = bridges.getIfAvailable(() -> (request, tenant) -> null);

        http
            .securityMatcher("/oauth2/**")
            .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
            .headers(headers -> {
                // 协议响应必须禁止缓存（RFC 6749 §5.1）；其余安全头由接入层统一注入，这里不重复写
                headers.defaultsDisabled();
                headers.addHeaderWriter(new CacheControlHeadersWriter());
            })
            .requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(
                    SessionCreationPolicy.STATELESS))
            .oauth2ResourceServer(resource -> resource
                .bearerTokenResolver(TenantAuthorizationServerConfiguration::resolveBearerToken)
                .jwt(jwt -> jwt.decoder(new TenantAwareJwtDecoder(signatureDecoder, states))))
            .oauth2AuthorizationServer(authorizationServer -> authorizationServer
                .authorizationServerSettings(settings)
                .registeredClientRepository(registeredClients)
                .authorizationService(authorizations)
                .authorizationConsentService(consents)
                .tokenGenerator(tokenGenerator(jwkSource, registeredClients, properties))
                .authorizationEndpoint(endpoint -> {
                    // 等锁超时这类「状态无法判定」的失败在授权端点上也按 503 应答，与令牌、自省、撤销端点一致
                    endpoint.errorResponseHandler(new TenantProtocolErrorHandler(new TenantAuthorizationEndpointErrorHandler()));
                    // 同意提交是等待同意的授权记录上的一次状态转换：按 state 锁行，同一 state 的并发提交只成功一条
                    endpoint.authenticationProviders(providers -> replace(providers,
                        OAuth2AuthorizationConsentAuthenticationProvider.class,
                        delegate -> new TenantConsentAuthenticationProvider(delegate, rowLock)));
                    if (StringUtils.hasText(properties.consentPage())) {
                        endpoint.consentPage(properties.consentPage());
                    }
                })
                .tokenEndpoint(endpoint -> endpoint
                    .authenticationProviders(providers -> wrapTokenProviders(providers, rowLock, states))
                    .errorResponseHandler(unavailableIsServiceUnavailable()))
                // 公开客户端凭 client_id 刷新与撤销：框架只认带 code_verifier 的公开客户端请求。
                // 公开客户端的认证只在令牌端点与撤销端点上成立，框架的 PKCE 转换器交由本服务的转换器在令牌端点上调用
                .clientAuthentication(clientAuthentication -> clientAuthentication
                    .authenticationConverters(converters -> converters.add(new TenantPublicClientAuthenticationConverter(
                        settings, detachPkceConverter(converters))))
                    .authenticationProviders(providers -> replace(providers, PublicClientAuthenticationProvider.class,
                        delegate -> new TenantPublicClientAuthenticationProvider(delegate, registeredClients))))
                .tokenIntrospectionEndpoint(endpoint -> endpoint
                    .authenticationProviders(providers -> replace(providers,
                        OAuth2TokenIntrospectionAuthenticationProvider.class,
                        delegate -> new TenantTokenIntrospectionAuthenticationProvider(
                            delegate, authorizations, states, signatureDecoder)))
                    .errorResponseHandler(unavailableIsServiceUnavailable()))
                .tokenRevocationEndpoint(endpoint -> endpoint
                    .authenticationProviders(providers -> replace(providers, OAuth2TokenRevocationAuthenticationProvider.class,
                        delegate -> new TenantTokenRevocationAuthenticationProvider(
                            rowLock, authorizations, blacklist, signatureDecoder)))
                    .errorResponseHandler(unavailableIsServiceUnavailable()))
                .oidc(oidc -> oidc.userInfoEndpoint(userInfo -> userInfo
                    .userInfoMapper(new TenantOidcUserInfoMapper(users))
                    // 框架的端点过滤器把提供器抛出的存储异常包成带内部消息的 invalid_request：
                    // 这里翻成 temporarily_unavailable，并按 503 应答
                    .authenticationProviders(providers -> replace(providers, OidcUserInfoAuthenticationProvider.class,
                        delegate -> new TenantUserInfoAuthenticationProvider(delegate)))
                    .errorResponseHandler(new TenantProtocolErrorHandler(new TenantUserInfoErrorHandler())))))
            .with(new TenantAuthorizationServerConfigurer(
                    new TenantPathContextFilter(tenants, accessGuard, properties, settings),
                    new TenantDiscoveryFilter(settings),
                    new TokenEndpointRateLimitFilter(rateLimiter),
                    new TenantAuthorizationEndpointAuthenticationFilter(bridge)), Customizer.withDefaults());
        SecurityFilterChain filterChain = http.build();
        TenantAuthorizationServerConfigurer.withoutServletSession(filterChain);
        return filterChain;
    }

    /** 只有 userinfo 端点读取 Bearer 访问令牌；其余协议端点一律忽略请求上的 Bearer 头。 */
    private static String resolveBearerToken(HttpServletRequest request) {
        return USERINFO_ENDPOINT.matches(request)
                ? new DefaultBearerTokenResolver().resolve(request)
                : null;
    }

    private static OAuth2TokenGenerator<OAuth2Token> tokenGenerator(JWKSource<SecurityContext> jwkSource,
            TenantRegisteredClientRepository registeredClients, OAuth2ServerProperties properties) {
        JwtGenerator jwtGenerator = new JwtGenerator(new NimbusJwtEncoder(jwkSource));
        jwtGenerator.setJwtCustomizer(new TenantTokenCustomizer(registeredClients, properties));
        return new DelegatingOAuth2TokenGenerator(jwtGenerator, new DelegationChainRefreshTokenGenerator());
    }

    /**
     * 令牌、自省与撤销端点的错误响应：{@code temporarily_unavailable} 应答 HTTP 503，其余协议错误沿用框架端点过滤器的
     * 应答（HTTP 400 + 协议错误 JSON）。
     */
    private static TenantProtocolErrorHandler unavailableIsServiceUnavailable() {
        return new TenantProtocolErrorHandler(new OAuth2ErrorAuthenticationFailureHandler());
    }

    /**
     * 令牌端点的认证提供器：授权码兑换与刷新令牌换成带行锁事务与状态核对的包装；设备码与令牌交换
     * 两种授权本服务不提供，换成回 {@code unsupported_grant_type} 的提供器。
     */
    private static void wrapTokenProviders(List<AuthenticationProvider> providers, AuthorizationRowLock rowLock,
            OAuth2AuthorizationStateValidator states) {
        replace(providers, OAuth2AuthorizationCodeAuthenticationProvider.class,
                delegate -> TenantGrantAuthenticationProvider.authorizationCode(delegate, rowLock, states));
        replace(providers, OAuth2RefreshTokenAuthenticationProvider.class,
                delegate -> TenantGrantAuthenticationProvider.refreshToken(delegate, rowLock, states));
        replace(providers, OAuth2DeviceCodeAuthenticationProvider.class,
                delegate -> UnsupportedGrantAuthenticationProvider.forType(OAuth2DeviceCodeAuthenticationToken.class));
        replace(providers, OAuth2TokenExchangeAuthenticationProvider.class,
                delegate -> UnsupportedGrantAuthenticationProvider.forType(OAuth2TokenExchangeAuthenticationToken.class));
    }

    /**
     * 取出框架的公开客户端（PKCE）转换器，改由 {@link TenantPublicClientAuthenticationConverter} 只在令牌端点上调用。
     * 框架的转换器不区分端点，留在链里的话公开客户端能凭 PKCE 证明在自省端点完成认证。
     */
    private static AuthenticationConverter detachPkceConverter(List<AuthenticationConverter> converters) {
        for (int index = 0; index < converters.size(); index++) {
            if (converters.get(index) instanceof PublicClientAuthenticationConverter pkce) {
                converters.remove(index);
                return pkce;
            }
        }
        throw new IllegalStateException("客户端认证的转换器里没有框架的公开客户端转换器，无法限定它生效的端点");
    }

    /**
     * 把框架注册的某一类认证提供器换成包装后的实现。框架没有找到对应类型时立即失败：那意味着上游改了
     * 提供器的构成，本服务的事务、行锁与状态核对会整体落空。
     */
    private static void replace(List<AuthenticationProvider> providers, Class<?> providerType,
            UnaryOperator<AuthenticationProvider> replacement) {
        for (int i = 0; i < providers.size(); i++) {
            if (providerType.isInstance(providers.get(i))) {
                providers.set(i, replacement.apply(providers.get(i)));
                return;
            }
        }
        throw new IllegalStateException("授权服务器的端点上没有注册预期的认证提供器: " + providerType.getName());
    }
}
