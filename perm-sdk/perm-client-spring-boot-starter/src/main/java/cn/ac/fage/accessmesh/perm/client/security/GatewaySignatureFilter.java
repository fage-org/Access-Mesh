package cn.ac.fage.accessmesh.perm.client.security;

import cn.ac.fage.accessmesh.perm.client.enums.PermClientErrorCode;
import cn.ac.fage.accessmesh.perm.common.security.Ed25519Keys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Outcome;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Presentation;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Clock;
import java.util.Map;

/**
 * Gateway 内部身份凭证验签过滤器（SDK Servlet 接入方共享，T-ACCESS-180）。
 * <p>
 * Gateway 的 SignatureEnrichFilter 用私钥签发内部身份凭证（签名域见 {@link GatewayIdentityCredential}），
 * 经身份头与三枚签名头透传。本过滤器只持 Gateway 的公钥，按本次请求的事实（方法、请求 URI、
 * 转发 IP 首段）重建签名域后验签：凭证缺失、过期、密钥标识未登记、任一字段与请求不符的请求一律拒绝
 * （信封 code=30003，HTTP 200——业务错误语义）。
 * </p>
 * <p>
 * 公钥清单（{@code perm.client.signature.public-keys}，环境变量 {@code ACCESSMESH_SIGNATURE_PUBLIC_KEYS}）
 * 未配置时 fail-closed：凡携带身份头的请求一律拒绝（不静默放行）。信任边界的根本保障仍是网络隔离
 * （业务服务仅 Gateway 可达），签名校验是纵深防御/直连自证示例，不替代网络隔离。
 * </p>
 */
public class GatewaySignatureFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(GatewaySignatureFilter.class);

    private final GatewayIdentityVerifier verifier;
    private final ObjectMapper objectMapper;
    /** 公钥清单是否已配置；未配置时启动即报错，提示所有携带身份头的请求都会被拒绝。 */
    private final boolean publicKeysConfigured;

    public GatewaySignatureFilter(
            // 生产装配唯一入口=PermClientServletSecurityAutoConfiguration @Bean 方法（@Value 注入，
            // 默认值表达式单源在其方法签名）；本构造器无 @Component，@Value 在此为死注解已移除
            //（2026-10-06 逐任务评审清扫——双源默认值漂移面）
            String publicKeys,
            String targetService,
            ObjectMapper objectMapper) {
        Map<String, PublicKey> registeredKeys = Ed25519Keys.parsePublicKeys(publicKeys);
        if (registeredKeys.isEmpty()) {
            this.publicKeysConfigured = false;
        } else {
            if (targetService == null || targetService.isBlank()) {
                throw new IllegalStateException(
                    "已配置网关内部身份凭证的验签公钥，但本服务标识缺失（perm.client.signature.target-service）。");
            }
            this.publicKeysConfigured = true;
        }
        // 公钥清单为空也照常构造验签器：此时一切凭据都按未知密钥拒绝，不存在跳过验签的分支
        this.verifier = new GatewayIdentityVerifier(registeredKeys, targetService == null ? "" : targetService,
            GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS, Clock.systemUTC());
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    void logUnconfiguredPublicKeys() {
        if (!publicKeysConfigured) {
            log.error("验签公钥未配置（perm.client.signature.public-keys / ACCESSMESH_SIGNATURE_PUBLIC_KEYS）："
                + "携带身份头的请求将被一律拒绝（fail-closed）");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String userId = request.getHeader(GatewayIdentityCredential.HEADER_USER_ID);
        String tenantId = request.getHeader(GatewayIdentityCredential.HEADER_TENANT_ID);
        if (userId == null && tenantId == null) {
            // 无身份头：不属本过滤器职责（未走 Gateway 链路由业务接口按 30002 拒绝）
            chain.doFilter(request, response);
            return;
        }
        Outcome outcome = verifier.verify(new Presentation(
            tenantId,
            userId,
            request.getHeader(GatewayIdentityCredential.HEADER_SUBJECT_TYPE),
            request.getHeader(GatewayIdentityCredential.HEADER_KEY_ID),
            request.getHeader(GatewayIdentityCredential.HEADER_EXPIRES_AT),
            request.getHeader(GatewayIdentityCredential.HEADER_SIGNATURE),
            request.getMethod(),
            request.getRequestURI(),
            GatewayIdentityCredential.clientIp(request.getHeader(GatewayIdentityCredential.FORWARDED_FOR_HEADER))));
        if (outcome != Outcome.ACCEPTED) {
            // 头值与原始路径由请求方控制：写入日志前截断，与 Gateway 拒绝日志的上限一致
            log.warn("网关身份凭证验签拒绝：{}，userId={}，{} {}", outcome, limited(userId, 128), request.getMethod(),
                limited(request.getRequestURI(), 512));
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/json");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(objectMapper.writeValueAsString(
                cn.ac.fage.accessmesh.common.model.R.fail(
                    PermClientErrorCode.SIGNATURE_INVALID.getCode(),
                    PermClientErrorCode.SIGNATURE_INVALID.getMessage())));
            return;
        }
        chain.doFilter(request, response);
    }

    private static String limited(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
