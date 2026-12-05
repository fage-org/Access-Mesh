package cn.ac.fage.accessmesh.access.infrastructure.task;

import cn.ac.fage.accessmesh.access.platform.service.JobAppService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.time.Duration;
import static org.mockito.Mockito.*;

/** 启动就绪即对账调度；单轮对账失败不阻断下一轮（T-ACCESS-164 后审计清理任务已移除，只剩任务调度对账）。 */
class JobScheduleReconcilerTest {
    private final JobAppService jobs = mock(JobAppService.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(JobAppService.class, () -> jobs)
        .withUserConfiguration(JobScheduleReconciler.class);

    @Test void shouldReconcileSchedulesAtStartup() {
        runner.run(context -> {
            context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0],
                context.getSourceApplicationContext(), Duration.ZERO));
            verify(jobs).reconcileScheduledJobs();
            verifyNoMoreInteractions(jobs);
        });
    }

    @Test void shouldRetryReconciliationAfterFailure() {
        doThrow(new IllegalStateException("reconcile unavailable")).doNothing().when(jobs).reconcileScheduledJobs();
        runner.run(context -> {
            var reconciler = context.getBean(JobScheduleReconciler.class);
            reconciler.reconcile();
            reconciler.reconcile();
            verify(jobs, times(2)).reconcileScheduledJobs();
        });
    }
}
