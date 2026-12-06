package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.gateway.model.GatewayResponse;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 认证令牌过滤器
 * <p>
 * 验证Sa-Token并提取用户信息到exchange attributes。
 * 使用getLoginIdByToken(token)方法，该方法在WebFlux响应式环境中线程安全，
 * 不依赖ThreadLocal。
 * 执行顺序：-70
 * </p>
 */
@Component
public class AuthTokenFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AuthTokenFilter.class);

    private static final String SKIP_AUTH_ATTR = "skipAuth";
    private static final String USER_ID_ATTR = "userId";
    private static final String TENANT_ID_ATTR = "tenantId";
    private static final String SUBJECT_TYPE_CODE_ATTR = "subjectTypeCode";
    private static final String USER_NAME_ATTR = "userName";
    /** 租户门禁过滤器的输入：当前令牌的认证标记与账号会话里的当前凭据代次（T-ACCESS-167）。 */
    static final String STAMP_ATTR = "tenantSessionStamp";
    static final String CREDENTIAL_VERSION_ATTR = "tenantCredentialVersion";

    private final ObjectMapper objectMapper;

    /**
     * 构造函数注入JSON映射器
     *
     * @param objectMapper JSON序列化工具
     */
    public AuthTokenFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 过滤器执行逻辑
     * <p>
     * 1. 检查是否跳过认证（白名单路径）
     * 2. 从请求中提取Token
     * 3. 使用Token验证登录状态
     * 4. 提取用户信息并存入exchange attributes
     * </p>
     *
     * @param exchange 服务器Web交换对象
     * @param chain    过滤器链
     * @return Mono<Void> 处理结果
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Boolean skipAuth = exchange.getAttribute(SKIP_AUTH_ATTR);
        if (Boolean.TRUE.equals(skipAuth)) {
            return chain.filter(exchange);
        }

        String token = extractToken(exchange);
        if (token == null || token.isBlank()) {
            return writeUnauthorized(exchange, 401, "未登录");
        }

        // Sa-Token dao（生产为 SaTokenDaoRedisJackson，同步 StringRedisTemplate）全部为
        // 阻塞 Redis 调用：令牌映射读、活动超时读、续期（读 TTL+写）与会话读共 4-5 次往返。
        // GlobalFilter 在 Netty 事件循环执行，必须移到 boundedElastic，避免 Redis 延迟
        // 阻塞事件循环（T-ACCESS-011 评审修复）。以下 API 均不依赖 ThreadLocal 请求上下文
        // （线程上下文安全），exchange attributes 为 ConcurrentHashMap，跨线程写安全。
        // defer 而非 fromCallable：校验通过返回 null，fromCallable 会把 null 视为空完成
        // 导致放行分支被吞（既不转发也不拒绝）。
        return Mono.defer(() -> {
                String rejectMessage = validateSession(exchange, token);
                return rejectMessage != null
                    ? writeUnauthorized(exchange, 401, rejectMessage)
                    : chain.filter(exchange);
            })
            .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 阻塞式会话校验（仅在 boundedElastic 线程执行）。
     *
     * @return 拒绝原因消息；校验通过返回 null（身份已写入 exchange attributes）
     */
    private String validateSession(ServerWebExchange exchange, String token) {
        try {
            // getLoginIdByToken：无效/绝对过期令牌返回 null（不抛 NotLoginException），
            // null 必须按 401 处理而非 NPE→500（T-ACCESS-011 次生缺陷修复）
            Object loginId = StpUtil.getLoginIdByToken(token);
            if (loginId == null) {
                return "登录已过期";
            }

            // 无操作超时校验（§6.1 端到端一致）：getLoginIdByToken 只读 token→loginId 映射，
            // 不检查冻结也不续期；与 access-service RequestContextInterceptor 的
            // isLogin()（冻结→false）口径对齐：闲置超过 active-timeout 的令牌
            // （getTokenActiveTimeoutByToken == -2）按 401 拒绝，不得进入权限链与身份注入。
            // -1 表示检查未启用，放行。
            long activeRemaining = StpUtil.stpLogic.getTokenActiveTimeoutByToken(token);
            if (activeRemaining == SaTokenDao.NOT_VALUE_EXPIRE) {
                return "登录已过期";
            }

            // 会话身份从共享 Redis 的 SaSession 读取（access-service AuthAppServiceImpl 登录时
            // 写入 tenantId/subjectTypeCode/operatorName；键格式 Authorization:login:session:<loginId>）。
            // T-ACCESS-011 P0 修复：不可使用 StpUtil.getExtra(loginId,key)——默认 StpLogic
            // 下该 API 无条件抛 ApiDisabledException（仅 sa-token-jwt 插件支持），导致
            // 所有合法令牌请求恒 401「租户信息缺失」。
            // 先完整校核会话、标记与凭据代次再执行滑动续期：避免已失效或信息缺失的令牌白写一次 Redis 续期。
            String loginIdStr = loginId.toString();
            SaSession session = StpUtil.getSessionByLoginId(loginIdStr, false);

            Object tenantId = session != null ? session.get("tenantId") : null;
            if (tenantId == null) {
                log.warn("租户ID为空，loginId={}", loginIdStr);
                return "租户信息缺失";
            }
            SaSession tokenSession = StpUtil.getStpLogic().getTokenSessionByToken(token, false);
            TenantSessionStamp stamp = tokenSession == null ? null : TenantSessionStamp.from(
                tokenSession.get(TenantSessionStamp.EPOCH), tokenSession.get(TenantSessionStamp.CREDENTIAL_VERSION),
                tokenSession.get(TenantSessionStamp.FORCE_RESET));
            if (stamp == null) return "登录已过期，请重新登录";
            // 账号会话镜像用户当前凭据代次（登录/改密在用户行锁内写入，T-ACCESS-167）；
            // 缺失或已落后的令牌在续期前直接按会话失效拒绝，不延长失效令牌存活时间
            long currentCredentialVersion = TenantSessionStamp.currentCredentialVersion(
                session.get(TenantSessionStamp.CREDENTIAL_VERSION));
            if (currentCredentialVersion <= 0 || stamp.credentialVersion() != currentCredentialVersion) {
                return "登录已过期，请重新登录";
            }

            Object subjectTypeCode = session.get("subjectTypeCode");
            if (subjectTypeCode == null || subjectTypeCode.toString().isBlank()) {
                log.warn("主体类型为空，loginId={}", loginIdStr);
                return "登录信息缺失";
            }

            // 滑动续期：网关是全部业务请求的唯一入口，确认令牌与凭据代次有效后更新 last-active
            // （与 access-service getLoginIdAsLong 续期口径一致，双端幂等时间戳写无害）；
            // 否则仅使用 example-service 的活跃用户会被无操作超时误冻结
            StpUtil.stpLogic.updateLastActiveToNow(token);

            exchange.getAttributes().put(USER_ID_ATTR, loginId);
            exchange.getAttributes().put(STAMP_ATTR, stamp);
            exchange.getAttributes().put(CREDENTIAL_VERSION_ATTR, currentCredentialVersion);
            exchange.getAttributes().put(TENANT_ID_ATTR, tenantId);
            exchange.getAttributes().put(SUBJECT_TYPE_CODE_ATTR, subjectTypeCode.toString());

            // access-service 登录时写入的会话键 operatorName（供 X-User-Name 头透传）；
            // 缺失不阻断（历史会话/旧版本兼容），仅不设置 userName 属性
            Object operatorName = session.get("operatorName");
            if (operatorName != null) {
                exchange.getAttributes().put(USER_NAME_ATTR, operatorName.toString());
            }
            return null;
        } catch (NotLoginException e) {
            return "登录已过期";
        }
    }

    /**
     * 获取过滤器执行顺序
     * <p>
     * 顺序为-70，在白名单过滤器之后执行
     * </p>
     *
     * @return 顺序值
     */
    @Override
    public int getOrder() {
        return -70;
    }

    /**
     * 从请求中提取Token
     * <p>
     * 只消费 Authorization Bearer。网页 Cookie 已由前置 BrowserSessionFilter 完成来源、
     * CSRF 与会话绑定校核并内部转换；本过滤器不另开直接 Cookie 认证旁路。
     * </p>
     *
     * @param exchange 服务器Web交换对象
     * @return Token字符串，不存在时返回null
     */
    private String extractToken(ServerWebExchange exchange) {
        String authHeader = exchange.getRequest().getHeaders().getFirst("Authorization");
        return authHeader != null && authHeader.startsWith("Bearer ")
            ? authHeader.substring(7)
            : null;
    }

    /**
     * 写入未授权响应
     *
     * @param exchange 服务器Web交换对象
     * @param code     错误码
     * @param message  错误消息
     * @return Mono<Void> 响应结果
     */
    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, int code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        GatewayResponse resp = GatewayResponse.error(code, message);
        Object requestId = exchange.getAttribute("requestId");
        if (requestId != null) {
            resp.setRequestId(requestId.toString());
            // traceId 与 requestId 同值别名（T-PERM-021 F1.d 外评处置：对齐 GlobalExceptionHandler，
            // NON_NULL 下缺省即字段消失，401 路径不落单）
            resp.setTraceId(requestId.toString());
        }

        try {
            byte[] bytes = objectMapper.writeValueAsBytes(resp);
            DataBuffer buffer = response.bufferFactory().wrap(bytes);
            return response.writeWith(Mono.just(buffer));
        } catch (JacksonException e) {
            return response.setComplete();
        }
    }
}