package cn.ac.fage.accessmesh.common.security;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.util.StreamUtils;

/**
 * Gateway 与 access-service 共享的租户门禁协议（T-ACCESS-167 云原生形态）。
 * <p>
 * 每个租户一个键 {@code access:tenant-gate:{tenantId}}，值为 {@code {status}|{session_epoch}|{gate_revision}}
 * 并带短过期时间；读路径是普通单键 GET，写路径是单键 Lua，脚本不调用 {@code INFO}、不使用多键命令，
 * 单机、哨兵、Redis Cluster 与禁用 {@code INFO} 的托管 Redis 均可执行。门禁是生命周期协调状态：
 * 不进缓存目录、不用 L1，也不靠失效广播；键过期后由读路径回源数据库并按代次条件回填。
 * </p>
 * <p>
 * 键名不采用租户在前的缓存键格式（{@code CacheKeyUtil}）——它不是业务缓存条目。
 * </p>
 */
public final class TenantGateProtocol {
    private TenantGateProtocol() {}

    /**
     * Gateway 门禁回源端点（access-service 侧）。只接受内部服务认证；位于 /api/access 外部命名空间之外，
     * Gateway 路由谓词不覆盖，外部客户端无法经网关到达。
     */
    public static final String RESOLVE_PATH = "/internal/tenant-gate/resolve";

    private static final String SCRIPT_TEXT = loadScriptText();
    public static final RedisScript<String> SCRIPT = script();

    public static String key(long tenantId) {
        if (tenantId <= 0) {
            throw new IllegalArgumentException("tenantId must be positive");
        }
        return "access:tenant-gate:" + tenantId;
    }

    /** Redis 对非字符串键执行 GET 时回复 WRONGTYPE：这是格式非法的门禁记录，不是 Redis 故障。 */
    public static boolean isWrongType(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().startsWith("WRONGTYPE")) return true;
        }
        return false;
    }

    static String scriptText() {
        return SCRIPT_TEXT;
    }

    private static String loadScriptText() {
        try (InputStream in = new ClassPathResource("security/tenant-gate.lua").getInputStream()) {
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("tenant gate lua script missing from classpath", exception);
        }
    }

    private static RedisScript<String> script() {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setScriptText(SCRIPT_TEXT);
        script.setResultType(String.class);
        return script;
    }
}
