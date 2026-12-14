package cn.ac.fage.accessmesh.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 网关自定义配置属性类
 * <p>
 * 绑定到'gateway'前缀的配置属性，包含白名单、请求头、权限、签名等配置。
 * 通过application.yml中的gateway.*配置项进行配置。
 * </p>
 *
 * <p>T-ACCESS-003 评审 P1 修复（2026-08-14）：指定 Bean 名 {@code accessGatewayProperties}。
 * 默认 Bean 名 {@code gatewayProperties} 与 Spring Cloud Gateway 自带的
 * {@code org.springframework.cloud.gateway.config.GatewayProperties}（GatewayAutoConfiguration
 * 创建）同名冲突，导致上下文无法启动（归并前既有缺陷，由新 Gateway 上下文测试暴露）。
 * 注入点按类型（cn.ac.fage.accessmesh.gateway.config.GatewayProperties）查找不受影响。</p>
 *
 * <p>T-ACCESS-008（2026-08-21）：删除 {@code gateway.cache.l1.*}（快照 TTL/容量统一由
 * {@code GatewayCacheCatalog} 声明 + {@code accessmesh.cache.catalogs."gw:interface-admission-routes".*}
 * 与 {@code "gw:interface-admission-candidates".*} 运维覆盖，目录名随 T-ACCESS-059 / T-ACCESS-181 切链更新）
 * 与 {@code gateway.permission.fail-mode}（权限回源失败固定 fail-closed，
 * 不可切换）；新增 {@code snapshot-load-deadline} 快照加载全链路墙钟硬截止时间。</p>
 */
@Getter
@Setter
@Component("accessGatewayProperties")
@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    private Whitelist whitelist = new Whitelist();
    private Header header = new Header();
    private Permission permission = new Permission();
    private Signature signature = new Signature();
    private OAuth2 oauth2 = new OAuth2();

    /**
     * 白名单配置
     * <p>
     * 配置不需要认证和权限校验的路径列表。
     * 这些路径直接放行，如认证接口、公开资源等。
     * T-GW-007：/actuator/** 移出白名单——actuator 经独立管理端口提供，主端口不再暴露。
     * T-ACCESS-042（外评 P2 收窄）：/api/access/auth/** 整族放行会罩住运行时鉴权端点
     * （check/batch-check/query-resources/query-scopes/interface-admission，以及 T-ACCESS-181 起的两层
     * 准入快照 interface-admission-routes / interface-admission-candidates——
     * 旧形态在 /perm/api/perm/auth/* 不匹配旧 /auth/**，非等价替换）；收窄为会话入口族
     * 精确清单，与 access-service SecurityWebMvcConfig 密钥豁免清单同源。
     * T-GW-009：纳入 /api/access/user/reset-password（自助改密通道，定案⑤）。
     * </p>
     */
    @Getter
    @Setter
    public static class Whitelist {
        private List<String> paths = List.of(
            "/api/access/auth/captcha",
            "/api/access/auth/login",
            "/api/access/auth/browser-login",
            "/api/access/auth/browser-logout",
            "/api/access/auth/logout",
            "/api/access/auth/userinfo",
            "/api/access/auth/user-menu",
            "/api/access/auth/oauth2/**",
            "/api/access/user/reset-password"
        );
    }

    /**
     * OAuth2 委托令牌透传配置（T-ACCESS-013）
     * <p>
     * 命中路径的请求跳过会话校验/权限校验/身份头注入/身份头签名，
     * Authorization 头（OAuth2 JWT）原样透传给下游，由下游 access-service 的
     * OAuth2 JWT 认证分支验签 + 开放路径门禁（scope/audience/client_id 启用校验）判定。
     * 路径为 Gateway 外部口径（T-ACCESS-042 起无 StripPrefix，外部路径=服务路径，如
     * /api/access/**，由下游按同形路径匹配 access.oauth2.resource-paths）；
     * /api/access/auth/**（运行时鉴权端点除外）已在白名单中透传，无需重复配置。
     * 默认为空（无业务路径默认开放）。
     * </p>
     */
    @Getter
    @Setter
    public static class OAuth2 {
        private List<String> passthroughPaths = List.of();
    }

    /**
     * 请求头配置
     * <p>
     * 配置需要清理和增强的请求头列表。
     * - clean: 下游服务之前需要清理的请求头
     * - enrich: 需要从token中提取并添加的请求头
     * </p>
     */
    @Getter
    @Setter
    public static class Header {
        private List<String> clean = List.of(
            "X-User-Id",
            "X-Tenant-Id",
            "X-User-Name",
            "X-User-Roles",
            "X-User-Type",
            "X-Internal-Secret",
            "X-User-Signature",
            // T-ACCESS-180：内部身份凭证的过期时刻与密钥标识头随签名头一并清洗（外部伪造值不得到达下游）
            "X-Signature-Expires-At",
            "X-Signature-Key-Id",
            // T-GW-008：IP 条件信任面收口——外部传入的转发 IP 头一律删除，
            // 由 HeaderCleanFilter 以 Gateway 自身观测的 remoteAddr 重建 XFF 写回下游；
            // X-Forwarded-Host/Port/Proto/Prefix 与 Forwarded 同属外部可伪造的转发声明
            // （当前三服务零消费，清洗防未来 forward-headers-strategy 开启时伪造面复活）
            "X-Forwarded-For",
            "X-Real-IP",
            "X-Forwarded-Host",
            "X-Forwarded-Port",
            "X-Forwarded-Proto",
            "X-Forwarded-Prefix",
            "Forwarded"
        );
        private Enrich enrich = new Enrich();

        /**
         * 请求头增强
         * <p>
         * 配置从token中提取并添加到下游请求的请求头名称。
         * T-ACCESS-180：租户、用户、主体类型三枚身份头的头名是内部身份凭证协议的一部分，取
         * {@code perm-common} 的 {@code GatewayIdentityCredential} 常量，不在此配置——下游按固定头名读取，
         * 头名一旦可配，改动配置就会让全部已登录请求在下游验签失败。
         * </p>
         */
        @Getter
        @Setter
        public static class Enrich {
            private String requestId = "X-Request-Id";
            private String userName = "X-User-Name";
        }
    }

    /**
     * 权限配置
     * <p>
     * 配置权限校验服务的地址和策略。
     * </p>
     */
    @Getter
    @Setter
    public static class Permission {
        // T-ACCESS-010：目标由 permission-center 统一切换为 access-service
        private String serviceUrl = "lb://access-service";
        // T-ACCESS-059：操作准入在线判定（本地无通过分支回源/灰度强制在线用）
        private String interfaceAdmissionPath = "/api/access/auth/interface-admission";
        // T-ACCESS-181：操作准入快照拆为两层——服务路由表（与主体无关）与用户准入候选；
        // 两层与 access-service 整批切换，原 interface-admission-snapshot 端点随合并快照下线
        private String interfaceAdmissionRoutesPath = "/api/access/auth/interface-admission-routes";
        private String interfaceAdmissionCandidatesPath = "/api/access/auth/interface-admission-candidates";
        /**
         * 权限快照加载全链路墙钟硬截止时间（T-ACCESS-008，默认/上限 5 秒）。
         * <p>
         * 计时覆盖服务发现与负载均衡、连接、请求发送、access-service 处理、
         * 响应读取与解码，以及失效竞争触发的重试；同一授权请求内的所有尝试
         * 共享同一截止时间，不得因重试重新计时。超过截止时间不得写入 Gateway
         * 缓存并固定 fail-closed 返回 503。连接/响应分段超时不能替代该总截止。
         * 配置超过 5 秒时启动失败（GatewayCacheBoundaryValidator）。
         * </p>
         */
        private Duration snapshotLoadDeadline = Duration.ofSeconds(5);

        /**
         * 租户门禁回源总时限（T-ACCESS-167）：Redis 门禁键缺失、格式非法或处于预阻断时，经 access-service
         * 内部端点（{@code TenantGateProtocol.RESOLVE_PATH}，与 access-service 同源）读取数据库已提交事实。
         * 默认 500ms，含服务发现、连接、发送、处理与响应读取；超时或任何失败一律 fail-closed 503，
         * 不使用旧状态放行。超过 5 秒启动失败。
         */
        private Duration tenantGateResolveTimeout = Duration.ofMillis(500);

        /**
         * 仅要求已登录租户会话、免操作准入快照校验的路径清单（T-ACCESS-175）。
         * <p>
         * 与 {@code gateway.whitelist.paths} 的区别：命中本清单的请求仍须经由
         * {@code AuthTokenFilter}、{@code TenantGateFilter} 与身份头签名链路（未登录 401、
         * 租户停用被门禁拦截），仅在 {@code PermissionFilter} 跳过操作准入快照校验。
         * 适用于无状态只读辅助端点（如 CEL 表达式实时预检），既不向匿名流量开放，
         * 也避免因绑定特定管理操作码导致仅有其他菜单权限（如 ROLE:MANAGE 无 CONDITION:VIEW）的用户 403。
         * </p>
         */
        private List<String> authenticatedOnlyPaths = List.of(
            "/api/access/permission-condition/check-expression"
        );
    }

    /**
     * 签名配置
     * <p>
     * 内部身份凭证签发配置（T-ACCESS-180）。Gateway 独占 Ed25519 私钥签发短时凭证，
     * 下游服务与 access-service 只持公钥验签；签名功能始终启用，不设开关。
     * 请求头名是签发侧与验签侧的共同协议，取 {@code perm-common} 的
     * {@code GatewayIdentityCredential} 常量，不在此处配置。
     * </p>
     */
    @Getter
    @Setter
    public static class Signature {
        /**
         * 当前签名私钥的密钥标识
         * <p>
         * 随凭证下发，下游据此选择公钥。应通过环境变量 ACCESSMESH_SIGNATURE_ACTIVE_KID 配置；
         * 轮换时先在下游公钥清单登记新标识，再切换本值，最后撤销旧标识。
         * 未配置或非法时应用启动失败。
         * </p>
         */
        private String activeKid;

        /**
         * Ed25519 签名私钥
         * <p>
         * PKCS#8 DER 的 Base64，或 PEM 文本。应通过环境变量 ACCESSMESH_SIGNATURE_PRIVATE_KEY 配置；
         * 全网只此一处持有私钥。未配置或非法时应用启动失败。
         * </p>
         */
        private String privateKey;

        /**
         * 凭证有效期（短时）。过期时刻随凭证下发；下游按协议固定的有效期上限（300 秒）拒绝更长的凭证，本值须短于它。
         */
        private Duration timeToLive = Duration.ofSeconds(60);
    }
}
