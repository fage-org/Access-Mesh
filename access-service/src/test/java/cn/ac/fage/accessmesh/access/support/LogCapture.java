package cn.ac.fage.accessmesh.access.support;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.util.ArrayList;
import java.util.List;

/**
 * 捕获指定类 logger 日志行的测试工具（try-with-resources）。
 * <p>
 * log4j-core 主 jar 无 ListAppender（在 test-jar），测试内自实现最小 appender：append 在记录线程
 * 同步调用，无需并发容器。只捕获所挂 logger 自身的日志（logger 名=类全名），互不串扰。
 * </p>
 */
public final class LogCapture extends AbstractAppender implements AutoCloseable {

    /** appender 名去重序号：log4j2 同一 logger 上同名 appender 只保留先注册者的事件流，后注册者收不到日志。 */
    private static final java.util.concurrent.atomic.AtomicInteger SEQUENCE = new java.util.concurrent.atomic.AtomicInteger();

    private final org.apache.logging.log4j.core.Logger logger;
    private final Level level;
    private final org.apache.logging.log4j.Level previousLevel;
    private final List<String> messages = new ArrayList<>();

    private LogCapture(Class<?> owner, Level level) {
        super("test-log-capture-" + owner.getSimpleName() + "-" + SEQUENCE.incrementAndGet(), null, null, true, Property.EMPTY_ARRAY);
        this.logger = ((LoggerContext) LogManager.getContext(false)).getLogger(owner.getName());
        this.level = level;
        // 无 Spring 的单测走 log4j-core 默认配置（root=ERROR）：显式放开本 logger 到目标级别
        this.previousLevel = logger.getLevel();
        logger.addAppender(this);
        logger.setLevel(level);
        start();
    }

    /** 捕获 {@code owner} 类的 WARN 日志。 */
    public static LogCapture warn(Class<?> owner) {
        return new LogCapture(owner, Level.WARN);
    }

    @Override
    public void append(LogEvent event) {
        if (event.getLevel() == level) {
            messages.add(event.getMessage().getFormattedMessage());
        }
    }

    /** 以指定标记开头的日志行（如 {@code LOGIN_FAILED}）。 */
    public List<String> linesStartingWith(String marker) {
        return messages.stream().filter(message -> message.startsWith(marker)).toList();
    }

    @Override
    public void close() {
        logger.removeAppender(this);
        logger.setLevel(previousLevel);
        stop();
    }
}
