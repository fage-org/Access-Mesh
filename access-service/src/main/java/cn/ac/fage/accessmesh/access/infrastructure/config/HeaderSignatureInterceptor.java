package cn.ac.fage.accessmesh.access.infrastructure.config;

import cn.ac.fage.accessmesh.access.infrastructure.SecurityAttributes;
import cn.ac.fage.accessmesh.access.infrastructure.SignatureVerifier;
import cn.ac.fage.accessmesh.access.infrastructure.util.SecurityEventType;
import cn.ac.fage.accessmesh.access.infrastructure.util.SecurityLogUtil;
import cn.ac.fage.accessmesh.access.infrastructure.util.StringUtils;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Outcome;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

/**
 * 请求头签名校验拦截器（T-ACCESS-004 重构：验签逻辑抽取到 {@link SignatureVerifier}）。
 * <p>
 * 验证 Gateway 签发的内部身份凭证，确保 Gateway 注入的用户身份头未被篡改，防止请求头注入攻击。
 * 凭据绑定本服务、HTTP 方法、规范化路径、客户端 IP 与过期时刻（T-ACCESS-180），
 * 验签只持 Gateway 公钥。签名验证是强制执行的，不可通过配置禁用。
 * </p>
 * <p>决策树（T-ACCESS-004 调整，修复 G1——内部凭证路径不再无条件信任用户头；
 * T-PERM-070 增凭证路径首行）：</p>
 * <ol>
 *   <li>凭证认证通过（attribute SERVICE_PRINCIPAL，ServiceAuthArbiter 写入）→ 放行——
 *       凭证请求的用户/租户自报头一律不采信（凭证行派生），既不验签也不拒绝
 *       （service-authentication.md §3.2 状态表①行）。</li>
 *   <li>X-User-Id 头存在 → 无论是否内部凭证，必须验签（缺凭证 / 文法非法 / 过期 /
 *       密钥标识未登记 / 签名不匹配均拒绝）；验签通过后写
 *       {@link SecurityAttributes#ATTR_SIGNATURE_VERIFIED} attribute，
 *       供 {@link cn.ac.fage.accessmesh.access.infrastructure.RequestContextInterceptor} 绑定身份。</li>
 *   <li>内部凭证通过（attribute INTERNAL_AUTHENTICATED）且无 X-User-Id → 纯服务调用，放行。</li>
 *   <li>完全匿名（无 X-User-Id 无 X-Tenant-Id）→ 放行（未登录探活；actuator 健康检查已随 T-PERM-094 移独立管理端口）。</li>
 *   <li>仅 X-Tenant-Id 而无 X-User-Id 且非内部已认证 → 异常请求，403。</li>
 * </ol>
 */
@Component
public class HeaderSignatureInterceptor implements HandlerInterceptor {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(HeaderSignatureInterceptor.class);

    // 不泄露签名机制细节的通用错误消息
    private static final String ERROR_ACCESS_DENIED = "拒绝访问";
    private static final String ERROR_VALIDATION_FAILED = "请求验证失败";
    private static final String ERROR_AUTH_FAILED = "认证失败";

    private final SignatureVerifier signatureVerifier;

    public HeaderSignatureInterceptor(SignatureVerifier signatureVerifier) {
        this.signatureVerifier = signatureVerifier;
    }

    /**
     * 请求预处理 — 4 路径决策树（T-ACCESS-004：X-User-Id 恒需验签）。
     *
     * @param request  HTTP请求对象
     * @param response HTTP响应对象
     * @param handler  处理器对象
     * @return 验证通过返回true，否则返回false
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        String userId = request.getHeader(SignatureVerifier.HEADER_USER_ID);
        String tenantId = request.getHeader(SignatureVerifier.HEADER_TENANT_ID);
        boolean internalAuthenticated = Boolean.TRUE.equals(
            request.getAttribute(SecurityAttributes.ATTR_INTERNAL_AUTHENTICATED)
        );
        // 凭证路径（T-PERM-070）：自报头一律不采信（凭证行派生），跳过验签不拒绝
        if (request.getAttribute(SecurityAttributes.ATTR_SERVICE_PRINCIPAL) != null) {
            return true;
        }

        // 路径 1：用户身份头存在 → 恒需验签（含内部凭证场景，修复 G1：
        // 凭证持有者不得伪造 X-User-Id 冒充操作者）
        if (userId != null && !userId.isBlank()) {
            return verifyUserSignature(request, response, userId, tenantId);
        }

        // 路径 2：服务间内部调用（已通过 ServiceAuthArbiter 旧密钥策略校验，无用户头）
        if (internalAuthenticated) {
            return true;
        }

        // 路径 3：完全匿名（未登录探活；actuator 已移独立管理端口，T-PERM-094）
        if (StringUtils.isBlank(tenantId)) {
            return true;
        }

        // 路径 4：仅 tenantId 无 userId 且非内部已认证 — 异常请求
        SecurityLogUtil.logSecurityEvent(
            SecurityEventType.BLOCKED_REQUEST,
            request,
            "tenant-only request without internal authentication",
            null,
            tenantId
        );
        sendErrorResponse(response, HttpServletResponse.SC_FORBIDDEN, ERROR_ACCESS_DENIED);
        return false;
    }

    /**
     * 用户态验签完整流程；通过后写 SIGNATURE_VERIFIED attribute。
     * <p>
     * 凭据文法非法回 400；其余拒绝（缺凭证、过期、有效期超上限、密钥标识未登记、签名不匹配）
     * 一律 403，对外文案不区分原因，具体原因只进安全日志。
     * </p>
     */
    private boolean verifyUserSignature(HttpServletRequest request, HttpServletResponse response,
                                        String userId, String tenantId) throws Exception {
        Outcome outcome = signatureVerifier.verify(request);
        if (outcome == Outcome.ACCEPTED) {
            // 验签通过：写 attribute 供 RequestContextInterceptor 绑定可信身份
            request.setAttribute(SecurityAttributes.ATTR_SIGNATURE_VERIFIED, Boolean.TRUE);
            return true;
        }

        SecurityLogUtil.logSecurityEvent(
            SecurityEventType.INVALID_SIGNATURE,
            request,
            "网关身份凭证验签拒绝：" + outcome,
            userId,
            tenantId
        );
        int status = outcome == Outcome.MALFORMED_CREDENTIAL
            ? HttpServletResponse.SC_BAD_REQUEST : HttpServletResponse.SC_FORBIDDEN;
        String message = switch (outcome) {
            case MALFORMED_CREDENTIAL, EXPIRED -> ERROR_VALIDATION_FAILED;
            case MISSING_CREDENTIAL -> ERROR_ACCESS_DENIED;
            default -> ERROR_AUTH_FAILED;
        };
        sendErrorResponse(response, status, message);
        return false;
    }

    /**
     * 发送错误响应
     * <p>
     * 构造JSON格式的错误响应并写入响应流。
     * </p>
     *
     * @param response HTTP响应对象
     * @param status   HTTP状态码
     * @param message  错误消息
     */
    private void sendErrorResponse(HttpServletResponse response, int status, String message) throws Exception {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String json = String.format("{\"code\":%d,\"message\":\"%s\",\"data\":null,\"requestId\":null,\"traceId\":null}",
            status, message);
        response.getWriter().write(json);
    }
}
