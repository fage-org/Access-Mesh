package cn.ac.fage.accessmesh.access.tenant.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 租户门禁运行参数（{@code access.tenant.gate.*}）。
 * <p>
 * 门禁记录带短过期时间：丢失去最新的停用写入（异步复制故障切换、发布失败）时，旧状态在 Redis 中
 * 最多存活一个 TTL，之后由读路径回源数据库收敛。取值限定 15~30 秒，超出范围启动失败——
 * 调大会拉长该收敛窗口，调小会让回源频度失去意义。
 * </p>
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "access.tenant.gate")
public class TenantGateProperties {

    static final Duration MIN_TTL = Duration.ofSeconds(15);
    static final Duration MAX_TTL = Duration.ofSeconds(30);

    /** 门禁记录存活时间，默认 20 秒。 */
    private Duration ttl = Duration.ofSeconds(20);

    /** 绑定后校验取值范围；不合法直接拒绝启动。 */
    public void validate() {
        if (ttl == null || ttl.compareTo(MIN_TTL) < 0 || ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalStateException("access.tenant.gate.ttl 必须在 15~30 秒之间，当前值: " + ttl);
        }
    }
}
