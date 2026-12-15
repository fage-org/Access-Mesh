package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.lang.Nullable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 标准 OAuth2/OIDC 协议层参数（{@code access.oauth2.server.*}，T-ACCESS-183）。
 * <p>
 * 对外地址与签名密钥都没有默认值，缺失或取值不合法时绑定失败、服务不启动：对外地址缺失时各租户的 Issuer
 * 无从确定（经 Gateway 转发后请求上是内网地址，不能从请求推导）；签名密钥缺失时访问令牌无从签发。
 * 同意页地址可留空，留空时使用框架生成的默认同意页。
 * </p>
 *
 * @param issuer     对外地址：各租户 Issuer = {@code 对外地址 + /oauth2/{tenantCode}}
 * @param signing    RS256 签名密钥：当前签发用的密钥标识与可用的私钥清单
 * @param consentPage 同意页地址（可选）：留空时使用框架生成的默认同意页
 */
@ConfigurationProperties(prefix = "access.oauth2.server", ignoreUnknownFields = false)
public record OAuth2ServerProperties(Issuer issuer, Signing signing, @Nullable String consentPage) {

    public OAuth2ServerProperties {
        issuer = issuer == null ? new Issuer(null) : issuer;
        signing = signing == null ? new Signing(null, List.of()) : signing;
        consentPage = consentPage == null || consentPage.isBlank() ? null : validateConsentPage(consentPage.strip());
    }

    /**
     * 同意页地址：授权需要用户同意时，协议面重定向到这里并附带 {@code scope}、{@code client_id}、{@code state}
     * 三个查询参数（OIDC 授权码流程的同意提交）。可以是绝对地址（如前端的 {@code https://app.example.com/#/oauth2/consent}），
     * 也可以是相对本服务的路径（以单个 {@code /} 开头）。
     */
    private static String validateConsentPage(String configured) {
        // 以两个斜杠开头的路径（//host、/\host）会被浏览器当成协议相对地址，把 state 带到别的主机
        boolean relative = configured.startsWith("/") && !configured.startsWith("//") && !configured.startsWith("/\\");
        if (relative || configured.startsWith("http://") || configured.startsWith("https://")) {
            return configured;
        }
        throw new IllegalArgumentException(
                "access.oauth2.server.consent-page（环境变量 ACCESS_OAUTH2_CONSENT_PAGE）必须是绝对地址或以单个 / 开头的路径，当前值: "
                        + configured);
    }

    /**
     * 对外地址。
     *
     * @param publicBaseUrl {@code scheme://host[:port]}，不带路径、查询串或片段
     */
    public record Issuer(String publicBaseUrl) {

        public Issuer {
            publicBaseUrl = validate(publicBaseUrl);
        }

        static String validate(String configured) {
            String url = configured == null ? "" : configured.strip();
            String key = "access.oauth2.server.issuer.public-base-url（环境变量 ACCESS_OAUTH2_PUBLIC_BASE_URL）";
            if (url.isEmpty()) {
                throw new IllegalArgumentException(key + " 未配置：标准 OAuth2/OIDC 端点的对外地址必填");
            }
            URI uri;
            try {
                uri = new URI(url);
            }
            catch (URISyntaxException exception) {
                throw new IllegalArgumentException(key + " 不是合法 URL，当前值: " + url);
            }
            String scheme = uri.getScheme();
            // 端口：-1 表示未写；显式端口必须是 1～65535（java.net.URI 对越界端口照样解析成功）
            int port = uri.getPort();
            boolean plainOrigin = scheme != null && ("http".equals(scheme) || "https".equals(scheme))
                    && uri.getHost() != null && (port == -1 || port > 0 && port <= 65535)
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (uri.getRawPath() == null || uri.getRawPath().isEmpty());
            if (!plainOrigin) {
                throw new IllegalArgumentException(
                        key + " 必须是 http(s)://主机[:端口]，不带路径、查询串或片段，当前值: " + url);
            }
            return url;
        }

        /** 指定租户的 Issuer。租户编码只含小写字母、数字与连字符，可直接拼进路径。 */
        public String issuerFor(String tenantCode) {
            return publicBaseUrl + "/oauth2/" + tenantCode;
        }
    }

    /**
     * RS256 签名密钥。
     * <p>
     * {@code keys} 每项为 {@code kid=<私钥>}：私钥是 PKCS#8 DER 的 Base64（单行，适合放环境变量），或
     * {@code file:<路径>} 指向 PEM 文件（PKCS#8 或 PKCS#1）。私钥只在启动时读取并保存在内存里，不落库。
     * 轮换时新旧密钥并存于清单：全部密钥的公钥都进入 JWKS，只有 {@code activeKid} 用于签发。
     * </p>
     *
     * @param activeKid 当前签发用的密钥标识，必须在清单内
     * @param keys     可用私钥清单，至少一项
     */
    public record Signing(String activeKid, List<String> keys) {

        /** 密钥标识取值：与 Gateway 内部签名密钥标识同一规则（字母、数字、点、下划线、连字符，不超过 64 字符）。 */
        private static final Pattern KID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

        private static final String KEY = "access.oauth2.server.signing（环境变量 ACCESS_OAUTH2_SIGNING_ACTIVE_KID / ACCESS_OAUTH2_SIGNING_KEYS）";

        public Signing {
            // 归一后的清单赋给构造参数；校验只能用参数、不能读字段——紧凑构造器执行期间字段尚未赋值
            keys = keys == null ? List.of() : keys.stream().filter(key -> key != null && !key.isBlank()).toList();
            if (activeKid == null || !KID.matcher(activeKid).matches()) {
                throw new IllegalArgumentException(KEY + "：active-kid 必须是 1～64 位的字母、数字、点、下划线或连字符");
            }
            if (keys.isEmpty()) {
                throw new IllegalArgumentException(KEY + "：keys 至少配置一把私钥");
            }
            if (!material(keys).containsKey(activeKid)) {
                throw new IllegalArgumentException(KEY + "：active-kid 不在 keys 清单内，当前值: " + activeKid);
            }
        }

        /** 密钥标识到私钥材料的映射，当前签发用的密钥排第一；清单项的格式与重复标识在此被拒绝。 */
        public Map<String, String> keyMaterial() {
            Map<String, String> material = material(keys);
            Map<String, String> ordered = new LinkedHashMap<>();
            ordered.put(activeKid, material.get(activeKid));
            material.forEach((kid, value) -> {
                if (!kid.equals(activeKid)) {
                    ordered.put(kid, value);
                }
            });
            return ordered;
        }

        /**
         * 清单项 {@code kid=<私钥>} 到映射的解析。出错时只指出第几项：没有 {@code kid=} 前缀或标识不合规格式的项，
         * 内容可能就是漏写前缀的私钥本身，不能回显。
         */
        private static Map<String, String> material(List<String> keys) {
            Map<String, String> material = new LinkedHashMap<>();
            for (int index = 0; index < keys.size(); index++) {
                String entry = keys.get(index);
                String position = "keys 第 " + (index + 1) + " 项";
                int split = entry.indexOf('=');
                if (split < 0) {
                    throw new IllegalArgumentException(KEY + "：" + position + "须为 kid=<私钥>，缺少 kid= 前缀");
                }
                String kid = entry.substring(0, split).strip();
                if (!KID.matcher(kid).matches()) {
                    throw new IllegalArgumentException(KEY + "：" + position + "的 kid 须为 1～64 位的字母、数字、点、下划线或连字符");
                }
                String value = entry.substring(split + 1).strip();
                if (value.isEmpty()) {
                    throw new IllegalArgumentException(KEY + "：" + position + "（kid=" + kid + "）缺少私钥材料");
                }
                if (material.containsKey(kid)) {
                    throw new IllegalArgumentException(KEY + "：kid 重复，当前值: " + kid);
                }
                material.put(kid, value);
            }
            return material;
        }
    }
}
