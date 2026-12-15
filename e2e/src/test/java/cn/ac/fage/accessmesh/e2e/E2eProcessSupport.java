package cn.ac.fage.accessmesh.e2e;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

/** 共用进程机械操作；每条 E2E 仍独立持有进程、容器、身份及业务状态。 */
final class E2eProcessSupport {
    private E2eProcessSupport() {}

    /**
     * 共享类路径带入了 access-service 的 Spring Security 与 Spring Authorization Server（T-ACCESS-183），而 gateway
     * 与 example-service 的生产类路径上没有它们：不排除的话默认安全链会接管这两个服务的全部端点（example 的匿名
     * 就绪探针回 401）。类名取自两个 jar 的 AutoConfiguration.imports，由单测核对不多不少。
     */
    static final String LEAKED_SECURITY_AUTO_CONFIGURATIONS =
        "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.ReactiveUserDetailsServiceAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.web.reactive.ReactiveWebSecurityAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.actuate.web.reactive.ReactiveManagementWebSecurityAutoConfiguration,"
        + "org.springframework.boot.security.autoconfigure.rsocket.RSocketSecurityAutoConfiguration,"
        + "org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerAutoConfiguration,"
        + "org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerJwtAutoConfiguration";

    /** 启动入口：给定子进程的工作目录，返回 java 与内存参数之后的那几段命令行。 */
    @FunctionalInterface
    interface EntryPoint { List<String> arguments(Path workDir) throws IOException; }

    static ServiceHandle launch(String name, String mainClass, List<String> args,
                                Map<String, String> env, String childClasspath) throws IOException {
        // 类路径有三万多个字符，放在命令行上会超过 Windows 的 32,767 字符上限（CreateProcess error=206），
        // 所以写进启动器的参数文件，命令行上只留 @文件
        return launchCommand(name,args,env,
            workDir -> List.of("@" + writeClasspathArgFile(workDir, childClasspath), mainClass));
    }

    static ServiceHandle launchJar(String name,Path jar,List<String> args,Map<String,String> env) throws IOException {
        if(!Files.isRegularFile(jar)) throw new IOException("Executable service jar is missing: "+jar);
        return launchCommand(name,args,env,workDir -> List.of("-jar",jar.toAbsolutePath().toString()));
    }

    /**
     * 把类路径写进启动器的参数文件并返回它的绝对路径（子进程的工作目录另有其处，相对路径会被它解析错）。
     * 参数文件里引号内的反斜杠是转义符，所以路径一律改正斜杠；文件按 UTF-8 写，含空格与中文的路径都能原样读到。
     */
    static Path writeClasspathArgFile(Path workDir, String classpath) throws IOException {
        Path argFile = workDir.toAbsolutePath().resolve("classpath.args");
        Files.writeString(argFile, "-cp\n\"" + classpath.replace('\\', '/') + "\"\n", StandardCharsets.UTF_8);
        return argFile;
    }

    private static ServiceHandle launchCommand(String name,List<String> args,Map<String,String> env,
                                               EntryPoint entryPoint) throws IOException {
        String javaBin = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        int port = parsePort(args);

        Path workDir = Path.of("target", "e2e", name + "-" + System.nanoTime());
        Files.createDirectories(workDir);
        Path logFile = workDir.resolve("process.log");

        List<String> command = new ArrayList<>();
        command.add(javaBin);
        command.add("-Xms128m");
        command.add("-Xmx512m");
        // Short-lived E2E subprocesses skip C2 JIT to speed up Spring Boot startup.
        command.add("-XX:TieredStopAtLevel=1");
        command.add("-Dfile.encoding=UTF-8");
        command.addAll(entryPoint.arguments(workDir));
        command.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir.toFile());
        pb.environment().putAll(env);
        pb.redirectErrorStream(true);
        pb.redirectOutput(logFile.toFile());
        Process process = pb.start();

        ServiceHandle handle = new ServiceHandle(process, port, workDir);
        return handle;
    }

    static final class ServiceHandle {
        final Process process;
        final int port;
        final Path workDir;

        ServiceHandle(Process process, int port, Path workDir) {
            this.process = process;
            this.port = port;
            this.workDir = workDir;
        }

        int port() {
            return port;
        }

        void destroy() {
            process.destroy();
            try {
                if (!process.waitFor(15, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
            assertThat(process.isAlive()).as("子进程必须已退出").isFalse();
        }

        String logTail() {
            try {
                byte[] bytes = Files.readAllBytes(workDir.resolve("process.log"));
                String text = new String(bytes, StandardCharsets.UTF_8);
                List<String> lines = text.lines().toList();
                return String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()));
            } catch (IOException e) {
                return "<log unreadable: " + e.getMessage() + ">";
            }
        }
    }

    static int parsePort(List<String> args) {
        return args.stream()
            .filter(a -> a.startsWith("--server.port="))
            .mapToInt(a -> Integer.parseInt(a.substring("--server.port=".length())))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("缺少 --server.port 参数"));
    }

    static String filterOutTestClasses(String classpath) {
        List<String> kept = new ArrayList<>();
        for (String entry : classpath.split(java.io.File.pathSeparator)) {
            String normalized = entry.replace('\\', '/');
            if (!normalized.endsWith("/test-classes")) {
                kept.add(entry);
            }
        }
        return String.join(java.io.File.pathSeparator, kept);
    }

    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress("127.0.0.1", 0));
            return socket.getLocalPort();
        }
    }
    @FunctionalInterface
    interface ReadinessCheck { void await() throws InterruptedException; }

    static ServiceHandle readyOrDestroy(ServiceHandle handle, ReadinessCheck check) throws InterruptedException {
        try {
            check.await();
            return handle;
        } catch (RuntimeException | Error | InterruptedException failure) {
            try { handle.destroy(); }
            catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /**
     * Launches independent service subprocesses concurrently and waits for every handle to become ready.
     * If any service fails to start, every already-started handle is destroyed before rethrowing.
     */
    static List<ServiceHandle> startParallel(List<Callable<ServiceHandle>> launchers) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(launchers.size());
        List<Future<ServiceHandle>> futures = new ArrayList<>(launchers.size());
        try {
            for (Callable<ServiceHandle> launcher : launchers) {
                futures.add(pool.submit(launcher));
            }
            List<ServiceHandle> handles = new ArrayList<>(launchers.size());
            Throwable firstFailure = null;
            for (Future<ServiceHandle> future : futures) {
                try {
                    handles.add(future.get());
                } catch (ExecutionException e) {
                    if (firstFailure == null) {
                        firstFailure = e.getCause();
                    } else {
                        firstFailure.addSuppressed(e.getCause());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (firstFailure == null) {
                        firstFailure = e;
                    } else {
                        firstFailure.addSuppressed(e);
                    }
                }
            }
            if (firstFailure != null) {
                for (ServiceHandle handle : handles) {
                    if (handle != null) {
                        try { handle.destroy(); }
                        catch (RuntimeException | Error cleanup) { firstFailure.addSuppressed(cleanup); }
                    }
                }
                if (firstFailure instanceof Exception ex) throw ex;
                if (firstFailure instanceof Error err) throw err;
                throw new RuntimeException(firstFailure);
            }
            return handles;
        } finally {
            pool.shutdownNow();
        }
    }
}
