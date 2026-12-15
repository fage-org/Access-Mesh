package cn.ac.fage.accessmesh.e2e;

import org.junit.jupiter.api.Test;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;

class E2eProcessSupportTest {
    @TempDir Path directory;

    @Test
    void leakedSecurityAutoConfigurationsAreAllExcludedAndNothingStaleIsListed() throws Exception {
        Set<String> shipped = new TreeSet<>();
        Enumeration<URL> imports = getClass().getClassLoader()
            .getResources("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports");
        for (URL url : Collections.list(imports)) {
            // 只看 Spring Security 及其授权服务器在 Boot 里的两个模块
            if (!url.toString().contains("spring-boot-security")) continue;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    if (!line.isBlank()) shipped.add(line.strip());
                }
            }
        }
        assertThat(shipped).as("两个 jar 的自动配置类要能读到，否则这条锁是空的").isNotEmpty();
        assertThat(Set.of(E2eProcessSupport.LEAKED_SECURITY_AUTO_CONFIGURATIONS.split(",")))
            .containsExactlyInAnyOrderElementsOf(shipped);
    }

    @Test
    void classpathIsWrittenToAQuotedArgumentFileWithForwardSlashes() throws Exception {
        Path argFile = E2eProcessSupport.writeClasspathArgFile(directory,
            "D:\\repo\\a.jar;D:\\dir with space\\b.jar;D:\\中文\\c.jar");
        assertThat(argFile.isAbsolute()).as("子进程的工作目录另有其处，参数文件须用绝对路径引用").isTrue();
        assertThat(Files.readString(argFile)).isEqualTo(
            "-cp\n\"D:/repo/a.jar;D:/dir with space/b.jar;D:/中文/c.jar\"\n");
    }

    @Test
    void interruptedReadinessStopsTheUnreturnedProcess() throws Exception {
        Process process = mock(Process.class);
        when(process.waitFor(15, TimeUnit.SECONDS)).thenReturn(true);
        var handle = new E2eProcessSupport.ServiceHandle(process, 12345, directory);
        assertThatThrownBy(() -> E2eProcessSupport.readyOrDestroy(handle, () -> {
            throw new InterruptedException("readiness cancelled");
        })).isInstanceOf(InterruptedException.class).hasMessage("readiness cancelled");
        verify(process).destroy();
        verify(process, never()).destroyForcibly();
    }

    @Test
    void forcedTerminationIsAwaitedWhenGracefulStopTimesOut() throws Exception {
        Process process = mock(Process.class);
        when(process.waitFor(15, TimeUnit.SECONDS)).thenReturn(false);
        when(process.waitFor(10, TimeUnit.SECONDS)).thenReturn(true);
        new E2eProcessSupport.ServiceHandle(process, 12345, directory).destroy();
        var order = inOrder(process);
        order.verify(process).destroy();
        order.verify(process).waitFor(15, TimeUnit.SECONDS);
        order.verify(process).destroyForcibly();
        order.verify(process).waitFor(10, TimeUnit.SECONDS);
        order.verify(process).isAlive();
    }
}
