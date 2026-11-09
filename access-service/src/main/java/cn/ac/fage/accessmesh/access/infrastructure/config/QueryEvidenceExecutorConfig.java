package cn.ac.fage.accessmesh.access.infrastructure.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Duration;

/**
 * 冲突判定证据专属提交线程资源配置（T-ACCESS-152，设计见服务架构 §8 判定证据专属提交目标）。
 * <p>
 * 查询证据提交使用独立的有界命名执行器 {@code queryEvidenceExecutor}，与共享审计异步
 * （{@code accessAsyncExecutor}，T-ACCESS-007）容量隔离：证据为尽力而为语义，池满/停机时
 * 放弃本次提交（告警＋拒绝异常抛回提交方计失败指标），绝不在鉴权线程同步落库——
 * 消除 CallerRuns 形态的同线程双连接占用（T-ACCESS-151 场景 B 实测）。
 * 容量参数唯一来源为 application.yml {@code access.query-evidence.executor.*}
 * （2026-11-09 用户拍板 core=2/max=4/queue=100，{@code accessTaskExecutor} 同数值先例对齐；
 * max worker 数＝证据通道最大连接占用 4/10 Hikari），代码 {@code @Value} 带同值默认。
 * </p>
 */
@Configuration
public class QueryEvidenceExecutorConfig {

    private static final Logger log = LoggerFactory.getLogger(QueryEvidenceExecutorConfig.class);

    @Value("${access.query-evidence.executor.core-size:2}")
    private int corePoolSize;

    @Value("${access.query-evidence.executor.max-size:4}")
    private int maxPoolSize;

    @Value("${access.query-evidence.executor.queue-capacity:100}")
    private int queueCapacity;

    @Value("${access.query-evidence.executor.keep-alive:60s}")
    private Duration keepAlive;

    /**
     * 证据提交专属有界线程池（注册为 Spring Bean，容器统一管理初始化/销毁生命周期）。
     * <p>
     * 拒绝语义（对齐 {@code accessTaskExecutor}，T-ACCESS-009）：队列满＋线程满或停机时
     * 记告警后抛 {@code RejectedExecutionException}——{@code ThreadPoolTaskExecutor}
     * 转成 {@code TaskRejectedException} 同步抛回提交方（{@code QueryAuditCollector}
     * 既有 catch 承接：角色对去重标记回滚＋{@code evidenceSubmissionFailed} 计数），
     * 不降级调用者线程执行。
     * </p>
     *
     * @return 证据提交专属有界线程池
     */
    @Bean(name = "queryEvidenceExecutor")
    public ThreadPoolTaskExecutor queryEvidenceExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setKeepAliveSeconds((int) keepAlive.getSeconds());
        executor.setThreadNamePrefix("access-query-evidence-");
        executor.setRejectedExecutionHandler((runnable, poolExecutor) -> {
            log.error("证据提交线程池已满或已关闭，放弃本次证据提交（提交方计失败指标）: {}", runnable);
            throw new java.util.concurrent.RejectedExecutionException(
                "query evidence executor rejected: pool full or shutdown");
        });
        return executor;
    }
}
