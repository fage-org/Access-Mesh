package cn.ac.fage.accessmesh.access.infrastructure.config;

import cn.ac.fage.accessmesh.access.infrastructure.SecurityAttributes;
import cn.ac.fage.accessmesh.access.infrastructure.ServicePrincipal;
import cn.ac.fage.accessmesh.access.infrastructure.SignatureVerifier;
import cn.ac.fage.accessmesh.access.it.GatewayTestSignatures;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner.Issued;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HeaderSignatureInterceptor 决策树与网关身份凭证验签回归锁（T-ACCESS-180）。
 * <p>
 * 验签核心（签名域编码、密钥解析、有效期判定）由 perm-common 的 GatewayIdentityVerifierTest 锁定；
 * 本类锁定适配层：拦截器把「请求头 + 只能取自本次请求的事实（方法、请求 URI、转发 IP 首段）」
 * 交给验签器，以及验签结论到 HTTP 状态的映射。篡改用例先证明凭证原样到达时放行、再改动一处后拒绝，
 * 拒绝由该处改动单独引起。所有测试独立构造 request/response，不共享状态。
 * </p>
 */
class HeaderSignatureInterceptorTest {

    private static final String PATH = "/api/access/user/list";
    private static final String USER_ID = "100";
    private static final String TENANT_ID = "1";
    private static final long TTL_SECONDS = 60;

    private HeaderSignatureInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new HeaderSignatureInterceptor(
            GatewayTestSignatures.verifier());
    }

    /** 到达下游的用户请求：方法、路径与 Gateway 注入的三枚身份头。 */
    private static MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.addHeader(GatewayIdentityCredential.HEADER_USER_ID, USER_ID);
        request.addHeader(GatewayIdentityCredential.HEADER_TENANT_ID, TENANT_ID);
        request.addHeader(GatewayIdentityCredential.HEADER_SUBJECT_TYPE, GatewayTestSignatures.SUBJECT_TYPE);
        return request;
    }

    /** 把凭据装进发往指定方法与路径的请求。 */
    private static MockHttpServletRequest carrying(String method, String path, Issued issued) {
        return GatewayTestSignatures.carry(request(method, path), USER_ID, TENANT_ID, issued);
    }

    /** 把凭据装进发往 POST PATH 的请求。 */
    private static MockHttpServletRequest carrying(Issued issued) {
        return carrying("POST", PATH, issued);
    }

    private static void replaceHeader(MockHttpServletRequest request, String name, String value) {
        request.removeHeader(name);
        request.addHeader(name, value);
    }

    /** 凭据原样到达：放行。 */
    private void assertAccepted(MockHttpServletRequest req) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, resp, new Object())).isTrue();
        assertThat(resp.getStatus()).isEqualTo(200);
    }

    /** 拒绝：返回 false、状态码匹配、不写 SIGNATURE_VERIFIED。 */
    private void assertRejected(MockHttpServletRequest req, int status) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, resp, new Object())).isFalse();
        assertThat(resp.getStatus()).isEqualTo(status);
        Object verified = req.getAttribute(SecurityAttributes.ATTR_SIGNATURE_VERIFIED);
        assertThat(verified).isNull();
    }

    private static String bodyOf(MockHttpServletResponse resp) {
        return new String(resp.getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    @Nested
    @DisplayName("决策树：只对带用户身份头的请求验签")
    class DecisionTree {

        @Test
        @DisplayName("内部已认证且无 X-User-Id → 放行（纯服务调用）")
        void shouldPassThrough_whenInternalAuthenticatedWithoutUserId() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.addHeader(GatewayIdentityCredential.HEADER_TENANT_ID, TENANT_ID);
            req.setAttribute(SecurityAttributes.ATTR_INTERNAL_AUTHENTICATED, Boolean.TRUE);

            assertAccepted(req);
        }

        @Test
        @DisplayName("内部已认证 + X-User-Id 无凭证 → 403（T-ACCESS-004 修复 G1：内部凭证换不到用户头的信任）")
        void shouldReject_whenInternalAuthenticatedWithUserIdWithoutCredential() throws Exception {
            MockHttpServletRequest req = request("POST", PATH);
            req.setAttribute(SecurityAttributes.ATTR_INTERNAL_AUTHENTICATED, Boolean.TRUE);

            assertRejected(req, 403);
        }

        @Test
        @DisplayName("内部已认证 + X-User-Id + 有效凭证 → 放行并写 SIGNATURE_VERIFIED")
        void shouldPassThroughAndMarkVerified_whenInternalAuthenticatedWithValidCredential() throws Exception {
            MockHttpServletRequest req = GatewayTestSignatures.sign(request("POST", PATH), USER_ID, TENANT_ID);
            req.setAttribute(SecurityAttributes.ATTR_INTERNAL_AUTHENTICATED, Boolean.TRUE);

            assertAccepted(req);
            Object verified = req.getAttribute(SecurityAttributes.ATTR_SIGNATURE_VERIFIED);
            assertThat(verified).isEqualTo(Boolean.TRUE);
        }

        @Test
        @DisplayName("完全匿名（无身份头） → 放行")
        void shouldPassThrough_whenAnonymousRequest() throws Exception {
            assertAccepted(new MockHttpServletRequest());
        }

        @Test
        @DisplayName("仅 X-Tenant-Id 且非内部已认证 → 403")
        void shouldReject_whenTenantIdOnlyWithoutInternalAuth() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.addHeader(GatewayIdentityCredential.HEADER_TENANT_ID, TENANT_ID);

            assertRejected(req, 403);
        }

        @Test
        @DisplayName("有 X-User-Id 无凭证 → 403")
        void shouldReject_whenUserIdWithoutCredential() throws Exception {
            assertRejected(request("POST", PATH), 403);
        }

        @Test
        @DisplayName("有签名但缺密钥标识与过期时刻 → 403（凭证不完整即缺失）")
        void shouldReject_whenCredentialHeadersIncomplete() throws Exception {
            MockHttpServletRequest req = request("POST", PATH);
            replaceHeader(req, GatewayIdentityCredential.HEADER_SIGNATURE, "c2lnbmF0dXJl");

            assertRejected(req, 403);
        }

        @Test
        @DisplayName("凭证服务主体 + 伪造 X-User-Id → 放行且不写 SIGNATURE_VERIFIED（T-PERM-070：自报头不采信）")
        void shouldPassThroughWithoutMarkingVerified_whenServicePrincipalWithForgedUserIdHeader()
            throws Exception {
            MockHttpServletRequest req = request("POST", PATH);
            req.setAttribute(SecurityAttributes.ATTR_SERVICE_PRINCIPAL,
                new ServicePrincipal(1L, "example-service", "sc-x"));

            assertAccepted(req);
            Object verified = req.getAttribute(SecurityAttributes.ATTR_SIGNATURE_VERIFIED);
            assertThat(verified).isNull();
        }

        @Test
        @DisplayName("拒绝响应不外泄原因：文案是通用提示，不含验签结论")
        void shouldNotExposeRejectionReason_whenCredentialRejected() throws Exception {
            MockHttpServletRequest req = carrying("POST", "/api/access/role/list",
                GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH));
            MockHttpServletResponse resp = new MockHttpServletResponse();

            assertThat(interceptor.preHandle(req, resp, new Object())).isFalse();

            assertThat(bodyOf(resp)).contains("\"code\":403").contains("认证失败").doesNotContain("INVALID_SIGNATURE");
        }
    }

    @Nested
    @DisplayName("凭证与请求事实绑定：改动任一处即拒绝")
    class CredentialBoundToRequest {

        @Test
        @DisplayName("凭证与请求一致 → 放行并写 SIGNATURE_VERIFIED")
        void shouldPassThroughAndMarkVerified_whenCredentialMatchesRequest() throws Exception {
            MockHttpServletRequest req = carrying(GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH));

            assertAccepted(req);
            Object verified = req.getAttribute(SecurityAttributes.ATTR_SIGNATURE_VERIFIED);
            assertThat(verified).isEqualTo(Boolean.TRUE);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
            "/api/access/user/list;a=1",
            "/api/access/user//list",
            "/api/access/user/./list",
            "/api/access/user/list/",
            "/api/access/user/%6Cist"
        })
        @DisplayName("路径变体：Gateway 按规范化路径签发，下游收到带矩阵参数 / 重复斜杠 / 当前目录段 / 尾斜杠 / 编码非保留字符的原始路径 → 放行")
        void shouldPassThrough_whenRawPathIsVariantOfNormalizedPath(String rawPath) throws Exception {
            assertAccepted(carrying("POST", rawPath, GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH)));
        }

        @Test
        @DisplayName("篡改路径：凭证签给用户列表，请求改发角色列表 → 403")
        void shouldReject_whenPathTampered() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);

            assertAccepted(carrying(issued));
            assertRejected(carrying("POST", "/api/access/role/list", issued), 403);
        }

        @Test
        @DisplayName("篡改方法：凭证签给 POST，请求改为 DELETE → 403")
        void shouldReject_whenMethodTampered() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);

            assertAccepted(carrying(issued));
            assertRejected(carrying("DELETE", PATH, issued), 403);
        }

        @Test
        @DisplayName("篡改用户标识：凭证签给用户 100，X-User-Id 改成 200 → 403")
        void shouldReject_whenUserIdTampered() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_USER_ID, "200");

            assertAccepted(carrying(issued));
            assertRejected(tampered, 403);
        }

        @Test
        @DisplayName("篡改租户：凭证签给租户 1，X-Tenant-Id 改成 2 → 403")
        void shouldReject_whenTenantIdTampered() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_TENANT_ID, "2");

            assertAccepted(carrying(issued));
            assertRejected(tampered, 403);
        }

        @Test
        @DisplayName("篡改主体类型：X-User-Type 由 LOCAL_USER 改成 SERVICE_PRINCIPAL → 403")
        void shouldReject_whenSubjectTypeTampered() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_SUBJECT_TYPE, "SERVICE_PRINCIPAL");

            assertAccepted(carrying(issued));
            assertRejected(tampered, 403);
        }

        @Test
        @DisplayName("篡改客户端 IP：凭证按空 IP 签发，请求多出转发 IP 头 → 403")
        void shouldReject_whenClientIpAddedAfterIssuance() throws Exception {
            MockHttpServletRequest tampered = carrying(GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH));
            tampered.addHeader("X-Forwarded-For", "203.0.113.9");

            assertRejected(tampered, 403);
        }

        @Test
        @DisplayName("篡改客户端 IP：凭证按 203.0.113.9 签发，转发 IP 头首段改成 198.51.100.7 → 403")
        void shouldReject_whenClientIpChangedAfterIssuance() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH, "203.0.113.9");
            MockHttpServletRequest control = carrying(issued);
            control.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");
            MockHttpServletRequest tampered = carrying(issued);
            tampered.addHeader("X-Forwarded-For", "198.51.100.7, 10.0.0.1");

            assertAccepted(control);
            assertRejected(tampered, 403);
        }

        @Test
        @DisplayName("跨服务重放：签给 access-service 的凭证，送到按 example-service 验签的实例 → 403")
        void shouldReject_whenCredentialIssuedForAnotherTargetService() throws Exception {
            HeaderSignatureInterceptor exampleService =
                new HeaderSignatureInterceptor(GatewayTestSignatures.verifier("example-service"));
            MockHttpServletResponse resp = new MockHttpServletResponse();

            assertThat(exampleService.preHandle(carrying(GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH)),
                resp, new Object())).isFalse();
            assertThat(resp.getStatus()).isEqualTo(403);
        }
    }

    @Nested
    @DisplayName("凭证的签发方与有效期")
    class CredentialIssuerAndLifetime {

        @Test
        @DisplayName("密钥标识未登记：X-Signature-Key-Id 改成清单外的标识 → 403")
        void shouldReject_whenKeyIdChangedToUnregistered() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_KEY_ID, "retired-kid");

            assertAccepted(carrying(issued));
            assertRejected(tampered, 403);
        }

        @Test
        @DisplayName("他人私钥签发：沿用已登记的密钥标识 → 403")
        void shouldReject_whenSignedByUnregisteredPrivateKey() throws Exception {
            Issued forged = GatewayTestSignatures.issueWith(GatewayTestSignatures.unregisteredPrivateKey(),
                USER_ID, TENANT_ID, "POST", PATH);

            assertRejected(carrying(forged), 403);
        }

        @Test
        @DisplayName("凭证过期：签发于 120 秒前、有效期 60 秒 → 403")
        void shouldReject_whenCredentialExpired() throws Exception {
            Issued expired = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH,
                Duration.ofSeconds(TTL_SECONDS), Instant.now().minusSeconds(120));

            assertRejected(carrying(expired), 403);
        }

        @Test
        @DisplayName("有效期在上限内：签发即到期 60 秒后（上限 300 秒） → 放行")
        void shouldPassThrough_whenCredentialLifetimeWithinAcceptedMaximum() throws Exception {
            assertAccepted(carrying(GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH)));
        }

        @Test
        @DisplayName("有效期上限是协议常量：配置里写 perm.signature.max-ttl-seconds 不起作用，60 秒的凭证照常放行")
        void shouldIgnoreLifetimeCeilingProperty_whenAssembledBySpring() throws Exception {
            new ApplicationContextRunner()
                .withUserConfiguration(SignatureVerifier.class)
                .withPropertyValues("perm.signature.public-keys=" + GatewayTestSignatures.PUBLIC_KEYS,
                    "perm.signature.target-service=" + GatewayTestSignatures.TARGET_SERVICE,
                    "perm.signature.max-ttl-seconds=1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    HeaderSignatureInterceptor assembled =
                        new HeaderSignatureInterceptor(context.getBean(SignatureVerifier.class));
                    MockHttpServletResponse response = new MockHttpServletResponse();

                    assertThat(assembled.preHandle(carrying(GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH)),
                        response, new Object())).isTrue();
                });
        }

        @Test
        @DisplayName("有效期贴近上限：到期时刻在上限前 30 秒（上限 300 秒） → 放行")
        void shouldPassThrough_whenCredentialLifetimeIsJustInsideAcceptedMaximum() throws Exception {
            Issued nearCeiling = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH,
                Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS - 30), Instant.now());

            assertAccepted(carrying(nearCeiling));
        }

        @Test
        @DisplayName("有效期超上限：到期时刻在上限后 60 秒（上限 300 秒） → 403")
        void shouldReject_whenCredentialLifetimeExceedsAcceptedMaximum() throws Exception {
            Issued longLived = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH,
                Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS + 60), Instant.now());

            assertRejected(carrying(longLived), 403);
        }
    }

    @Nested
    @DisplayName("文法非法：400")
    class MalformedCredential {

        @Test
        @DisplayName("过期时刻不是整数 → 400")
        void shouldRejectAsBadRequest_whenExpiresAtNotNumeric() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_EXPIRES_AT, "soon");

            assertAccepted(carrying(issued));
            assertRejected(tampered, 400);
        }

        @Test
        @DisplayName("签名不是 Base64URL → 400")
        void shouldRejectAsBadRequest_whenSignatureNotBase64UrlEncoded() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_SIGNATURE, "%%%");

            assertAccepted(carrying(issued));
            assertRejected(tampered, 400);
        }

        @Test
        @DisplayName("签名解码后不是 64 字节 → 400")
        void shouldRejectAsBadRequest_whenSignatureLengthIsNot64Bytes() throws Exception {
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", PATH);
            MockHttpServletRequest tampered = carrying(issued);
            replaceHeader(tampered, GatewayIdentityCredential.HEADER_SIGNATURE,
                Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));

            assertAccepted(carrying(issued));
            assertRejected(tampered, 400);
        }

        @Test
        @DisplayName("请求路径含上跳段：即使持有目标路径的有效凭证也 → 400（不规范化后放行）")
        void shouldRejectAsBadRequest_whenRequestPathContainsParentSegment() throws Exception {
            // 凭证签给 /api/access/role/list；上跳段若被规范化，这条请求就等价于角色列表
            Issued issued = GatewayTestSignatures.issue(USER_ID, TENANT_ID, "POST", "/api/access/role/list");

            assertRejected(carrying("POST", "/api/access/user/../role/list", issued), 400);
        }
    }
}
