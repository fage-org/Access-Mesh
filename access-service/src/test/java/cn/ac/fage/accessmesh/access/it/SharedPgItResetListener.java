package cn.ac.fage.accessmesh.access.it;

import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.context.SaTokenContext;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.json.SaJsonTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Class-level isolation barrier for {@link SharedPgItBase} subclasses sharing one Spring context per fork.
 *
 * <p>Before each test class starts (and before its {@code @BeforeAll} runs):
 * <ol>
 *   <li>Truncates all user tables (preserving {@code flyway_schema_history}), re-runs
 *       {@code initialize_tenant_baseline(1)}, flushes the shared Redis logical DB, and clears thread-local state.</li>
 *   <li>Re-binds {@link SaManager}'s JVM-wide static holders ({@code SaTokenDao}, {@code SaTokenConfig},
 *       {@code SaTokenContext}, {@code SaJsonTemplate}) back to the live shared {@link ApplicationContext},
 *       preventing stale references left behind when an interleaved isolated {@code @DirtiesContext} test
 *       shuts down its own Redisson client.</li>
 * </ol>
 */
public final class SharedPgItResetListener extends AbstractTestExecutionListener {

    private static final AtomicBoolean FIRST_CLASS = new AtomicBoolean(true);

    @Override
    public int getOrder() {
        // Run before DependencyInjectionTestExecutionListener and @BeforeAll setup.
        return 1500;
    }

    @Override
    public void beforeTestClass(TestContext testContext) {
        clearThreadState();
        if (FIRST_CLASS.compareAndSet(true, false)) {
            ItInfra.prepareShared();
        } else {
            ItInfra.resetSharedState();
        }
        rebindSaManager(testContext.getApplicationContext());
    }

    @Override
    public void afterTestClass(TestContext testContext) {
        clearThreadState();
    }

    private static void rebindSaManager(ApplicationContext ctx) {
        ctx.getBeanProvider(SaTokenConfig.class).ifAvailable(SaManager::setConfig);
        ctx.getBeanProvider(SaTokenDao.class).ifAvailable(SaManager::setSaTokenDao);
        ctx.getBeanProvider(SaTokenContext.class).ifAvailable(SaManager::setSaTokenContext);
        ctx.getBeanProvider(SaJsonTemplate.class).ifAvailable(SaManager::setSaJsonTemplate);
    }

    private static void clearThreadState() {
        AccessRequestContext.clear();
        PermissionChangeContext.clear();
    }
}
