package cn.ac.fage.accessmesh.common.security;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisPipelineException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 同步租户门禁适配。
 * <p>
 * 状态变更的调用顺序：持数据库租户行锁 → {@link #block} 预阻断 → 更新数据库并提交 →
 * {@link #publish} 条件发布。{@link #repair} 只供持行锁核对过数据库事实的修复流程使用。
 * 读路径遇到 {@link TenantGateState#needsResolve()} 的状态时由调用方回源数据库，
 * 再以 {@link #publish} 回填。Redis 故障向上传播，入口按基础设施不可用拒绝。
 * </p>
 */
public final class RedisTenantGateStore {
    /** 门禁记录默认存活时间；过期后由读路径按需回源数据库并回填。 */
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(20);

    private final StringRedisTemplate redis;
    private final Duration ttl;

    public RedisTenantGateStore(StringRedisTemplate redis) {
        this(redis, DEFAULT_TTL);
    }

    public RedisTenantGateStore(StringRedisTemplate redis, Duration ttl) {
        this.redis = Objects.requireNonNull(redis);
        this.ttl = Objects.requireNonNull(ttl);
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("tenant gate ttl must be positive");
        }
    }

    /** 键缺失、格式非法与类型不符都返回 UNAVAILABLE，由读路径回源数据库事实并回填替换。 */
    public TenantGateState read(long tenantId) {
        return TenantGateState.fromWire(readWire(tenantId));
    }

    /**
     * 逐个单键读取并经流水线合并为一次往返（不用跨槽的 MGET 或多键 Lua，Cluster 下逐键路由）。
     * 没有记录的租户不出现在结果中；记录存在但无法识别（格式非法或类型不符）的以 UNAVAILABLE 上报，供修复流程替换。
     */
    public Map<Long, TenantGateState> readAll(List<Long> tenantIds) {
        if (tenantIds.isEmpty()) return Map.of();
        List<Long> ids = tenantIds.stream().distinct().toList();
        List<Object> values;
        try {
            values = redis.executePipelined((RedisCallback<Object>) connection -> {
                var commands = connection.stringCommands();
                for (Long id : ids) {
                    commands.get(TenantGateProtocol.key(id).getBytes(StandardCharsets.UTF_8));
                }
                return null;
            });
        } catch (RedisPipelineException exception) {
            // 流水线中任一命令出错即整体失败；类型不符的记录不是 Redis 故障，退回逐键读取
            if (!isWrongType(exception)) throw exception;
            return readOneByOne(ids);
        }
        if (values == null || values.size() != ids.size()) {
            throw new IllegalStateException("invalid tenant gate read response");
        }
        Map<Long, TenantGateState> result = new LinkedHashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            if (values.get(i) instanceof String text) result.put(ids.get(i), TenantGateState.fromWire(text));
        }
        return Collections.unmodifiableMap(result);
    }

    private Map<Long, TenantGateState> readOneByOne(List<Long> ids) {
        Map<Long, TenantGateState> result = new LinkedHashMap<>();
        for (Long id : ids) {
            if (Boolean.TRUE.equals(redis.hasKey(TenantGateProtocol.key(id)))) {
                result.put(id, TenantGateState.fromWire(readWire(id)));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private String readWire(long tenantId) {
        try {
            return redis.opsForValue().get(TenantGateProtocol.key(tenantId));
        } catch (DataAccessException exception) {
            if (!isWrongType(exception)) throw exception;
            return null;
        }
    }

    /** Redis 对非字符串键执行 GET 时回复 WRONGTYPE：这是格式非法的门禁记录，不是 Redis 故障。 */
    private static boolean isWrongType(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().startsWith("WRONGTYPE")) return true;
        }
        return false;
    }

    /** 预阻断：须在数据库租户行锁内、写入状态变更之前调用；记录带过期时间，遗留阻断由修复或过期收敛。 */
    public void block(long tenantId, TenantGateState current) {
        Objects.requireNonNull(current);
        execute(tenantId, "BLOCK", "BLOCKED", current.sessionEpoch(), current.gateRevision());
    }

    /** 数据库提交后的条件发布；false 表示现存记录代次不小于本次（已被更新的状态取代），不得报告为已就绪。 */
    public boolean publish(long tenantId, TenantGateState state) {
        return accepted(execute(tenantId, "PUBLISH", state));
    }

    /** 持行锁核对数据库事实后的修复发布；false 表示现存记录不落后于本次事实，保持不动。 */
    public boolean repair(long tenantId, TenantGateState state) {
        return accepted(execute(tenantId, "REPAIR", state));
    }

    private String execute(long tenantId, String operation, TenantGateState state) {
        Objects.requireNonNull(state);
        if (state.status() != TenantGateState.Status.ENABLED
            && state.status() != TenantGateState.Status.DISABLED) {
            throw new IllegalArgumentException("cannot write tenant gate state " + state.status());
        }
        return execute(tenantId, operation, state.status().name(), state.sessionEpoch(), state.gateRevision());
    }

    private String execute(long tenantId, String operation, String status, long epoch, long revision) {
        return redis.execute(TenantGateProtocol.SCRIPT, List.of(TenantGateProtocol.key(tenantId)),
            operation, status, Long.toString(epoch), Long.toString(revision), Long.toString(ttl.toMillis()));
    }

    private static boolean accepted(String result) {
        if (!"PUBLISHED".equals(result) && !"REJECTED".equals(result)) {
            throw new IllegalStateException("invalid tenant gate write response");
        }
        return "PUBLISHED".equals(result);
    }
}
