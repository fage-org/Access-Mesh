package cn.ac.fage.accessmesh.access.support;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.SqlSessionFactory;

import java.sql.Connection;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 统计实际 JDBC prepare 次数（按 SQL 片段归类）的 MyBatis 拦截器：验证合批时断言的是 SQL 条数，
 * 不是 DomainService 调用数。每个 SqlSessionFactory 安装一份（同 fork 内各测试类共用），用前 {@link #reset()}。
 */
@Intercepts(@Signature(type = StatementHandler.class, method = "prepare", args = {Connection.class, Integer.class}))
public final class SqlPrepareCounter implements Interceptor {

    /** 命中 {@code from operation_permission} 的语句数。 */
    public final AtomicInteger operations = new AtomicInteger();
    /** 命中 {@code from role_resource_permission} 的语句数。 */
    public final AtomicInteger grants = new AtomicInteger();

    private SqlPrepareCounter() {}

    /** 取得该 SqlSessionFactory 上的计数器，没有就安装一份。 */
    public static SqlPrepareCounter install(SqlSessionFactory sessions) {
        return sessions.getConfiguration().getInterceptors().stream().filter(SqlPrepareCounter.class::isInstance)
            .map(SqlPrepareCounter.class::cast).findFirst().orElseGet(() -> {
                SqlPrepareCounter installed = new SqlPrepareCounter();
                sessions.getConfiguration().addInterceptor(installed);
                return installed;
            });
    }

    public void reset() {
        operations.set(0);
        grants.set(0);
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        String sql = ((StatementHandler) invocation.getTarget()).getBoundSql().getSql().toLowerCase(Locale.ROOT);
        if (sql.contains("from operation_permission")) operations.incrementAndGet();
        if (sql.contains("from role_resource_permission")) grants.incrementAndGet();
        return invocation.proceed();
    }
}
