package cn.ac.fage.accessmesh.access.support;

import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 前 {@code failures} 次 append 抛异常的 appender（{@code ignoreExceptions=false}：异常经 logger 调用
 * 传回业务线程）。用于验证「日志后端故障不改变业务结果」；默认日志配置下 appender 自身吞掉异常，
 * 该场景只在非默认 appender 配置下出现。
 */
public final class FailingAppender extends AbstractAppender {

    private final AtomicInteger remaining;

    public FailingAppender(int failures) {
        super("test-log-failing", null, null, false, Property.EMPTY_ARRAY);
        remaining = new AtomicInteger(failures);
    }

    @Override
    public void append(LogEvent event) {
        if (remaining.getAndDecrement() > 0) {
            throw new IllegalStateException("log backend down");
        }
    }
}
