package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.perm.common.security.Ed25519Keys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Outcome;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Presentation;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.PublicKey;
import java.time.Clock;
import java.util.Map;

/**
 * 网关内部身份凭证验签服务（T-ACCESS-004 抽取；T-ACCESS-180 由全网共享的对称 HMAC
 * 切换为 Ed25519 公钥验签）。
 * <p>
 * 验证 Gateway 注入的用户身份请求头（X-User-Id / X-Tenant-Id / X-User-Type）未被篡改，防止请求头注入攻击。
 * 本服务只持 Gateway 的公钥，不持任何私钥：签名域覆盖
 * {@code tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp}，
 * 下游按本次请求的事实重建签名域后验签——凭据只能用于发往本服务的同一方法同一路径，
 * 改写任一字段、过期、密钥标识未登记一律拒绝。验签是强制性的——公钥或本服务标识未配置时应用无法启动。
 * </p>
 * <p>
 * 路径经 {@code RequestPathUtil#normalizedPath} 规范化后进入签名域，与 Gateway 签发侧同一实现；
 * 客户端 IP 取 Gateway 重建的转发 IP 头首段（T-GW-008：值=Gateway 观测的直连对端），头缺失即空串占位
 * （{@link GatewayIdentityCredential#clientIp}）。
 * </p>
 */
@Component
public class SignatureVerifier {

    private static final Logger log = LoggerFactory.getLogger(SignatureVerifier.class);

    /** 用户 ID 请求头（Gateway 注入）。 */
    public static final String HEADER_USER_ID = GatewayIdentityCredential.HEADER_USER_ID;
    /** 租户 ID 请求头（Gateway 注入）。 */
    public static final String HEADER_TENANT_ID = GatewayIdentityCredential.HEADER_TENANT_ID;
    /** 网关内部身份凭证签名请求头。 */
    public static final String HEADER_SIGNATURE = GatewayIdentityCredential.HEADER_SIGNATURE;

    /** 已登记的公钥清单：{@code kid=<公钥 Base64>,...}（环境变量 ACCESSMESH_SIGNATURE_PUBLIC_KEYS）。 */
    @Value("${perm.signature.public-keys:}")
    private String publicKeys;

    /** 本服务编码，须与 Gateway 路由元数据 serviceCode 一致。 */
    @Value("${perm.signature.target-service:}")
    private String targetService;

    private GatewayIdentityVerifier verifier;

    /**
     * 校验配置并初始化验签器；公钥清单为空、条目非法或本服务标识缺失时启动失败（强制）。
     */
    @PostConstruct
    public void validateConfiguration() {
        Map<String, PublicKey> registeredKeys = Ed25519Keys.parsePublicKeys(publicKeys);
        if (registeredKeys.isEmpty()) {
            throw new IllegalStateException("网关内部身份凭证的验签公钥未配置。应用无法在缺少验签配置的情况下启动。");
        }
        if (targetService == null || targetService.isBlank()) {
            throw new IllegalStateException("网关内部身份凭证验签的本服务标识未配置。应用无法在缺少验签配置的情况下启动。");
        }
        this.verifier = new GatewayIdentityVerifier(registeredKeys, targetService,
            GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS, Clock.systemUTC());
        log.info("网关内部身份凭证验签已初始化。已登记公钥 {} 把，本服务 {}，可接受有效期上限 {} 秒",
            registeredKeys.size(), targetService, GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS);
    }

    /**
     * 验证随请求到达的网关身份凭证。
     *
     * @param request HTTP 请求
     * @return {@link Outcome#ACCEPTED} 表示凭据有效；其余取值即拒绝原因
     */
    public Outcome verify(HttpServletRequest request) {
        return verifier.verify(new Presentation(
            request.getHeader(HEADER_TENANT_ID),
            request.getHeader(HEADER_USER_ID),
            request.getHeader(GatewayIdentityCredential.HEADER_SUBJECT_TYPE),
            request.getHeader(GatewayIdentityCredential.HEADER_KEY_ID),
            request.getHeader(GatewayIdentityCredential.HEADER_EXPIRES_AT),
            request.getHeader(HEADER_SIGNATURE),
            request.getMethod(),
            request.getRequestURI(),
            GatewayIdentityCredential.clientIp(
                request.getHeader(GatewayIdentityCredential.FORWARDED_FOR_HEADER))));
    }

    /**
     * 解析 X-User-Id 头为 Long；缺失或格式无效返回 null。
     */
    public Long parseUserId(HttpServletRequest request) {
        return parseId(request.getHeader(HEADER_USER_ID));
    }

    /**
     * 解析 X-Tenant-Id 头为 Long；缺失或格式无效返回 null。
     */
    public Long parseTenantId(HttpServletRequest request) {
        return parseId(request.getHeader(HEADER_TENANT_ID));
    }

    private static Long parseId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
