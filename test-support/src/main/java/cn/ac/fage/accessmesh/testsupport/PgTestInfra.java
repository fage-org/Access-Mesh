package cn.ac.fage.accessmesh.testsupport;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared PG lifecycle; service schemas and their explicit seed SQL remain caller-owned.
 *
 * <p>Default mode uses a reusable Testcontainers PostgreSQL container configured with non-durable
 * test tuning ({@code fsync=off}, {@code synchronous_commit=off}, {@code full_page_writes=off})
 * to eliminate unnecessary disk flush latency during database cloning and bulk test writes.
 *
 * <p>Local persistent mode ({@code -Dtest.useLocalInfra=true}) connects directly to a pre-started
 * local test PostgreSQL instance (default {@code 127.0.0.1:55432}, credentials {@code perm/perm},
 * admin DB {@code it_hub}) without initializing Docker/Testcontainers per fork.
 */
public final class PgTestInfra {
    public static final String USERNAME = "perm";
    public static final String PASSWORD = "perm";
    private static final Object CONTAINER_LOCK = new Object();
    private static volatile PostgreSQLContainer postgresContainer;

    /**
     * Builds the caller-owned schema on a freshly created database (raw DDL, a migration tool, ...).
     * Receives the template JDBC URL; the seed SQL (if any) runs afterwards on a separate connection.
     */
    @FunctionalInterface
    public interface SchemaInitializer {
        void initialize(String jdbcUrl);
    }

    private final SchemaInitializer schema;
    private final String seedSql;
    private final String prefix;
    private final String template;
    private final String sharedDatabase;
    private final Map<Class<?>, Binding> bindings = new HashMap<>();
    private boolean ready;
    private boolean sharedReady;

    private record Binding(String database, boolean fromTemplate) {}

    /** Raw SQL file schema, executed as a single script on the fresh template database. */
    public PgTestInfra(String namespace, Path ddl, String seedSql) {
        this(namespace, rawDdl(ddl), seedSql);
    }

    public PgTestInfra(String namespace, SchemaInitializer schema, String seedSql) {
        if (namespace == null || !namespace.matches("[a-z][a-z0-9]{0,11}")) {
            throw new IllegalArgumentException("Invalid test database namespace");
        }
        this.schema = schema;
        this.seedSql = seedSql;
        this.prefix = "it_" + namespace + "_f" + TestForkSlot.number() + "_";
        this.template = prefix + "tpl";
        this.sharedDatabase = prefix + "shared";
    }

    public static boolean useLocalInfra() {
        return Boolean.parseBoolean(System.getProperty("test.useLocalInfra", "false"));
    }

    public static String username() {
        return useLocalInfra() ? prop("test.local.pg.username", USERNAME) : USERNAME;
    }

    public static String password() {
        return useLocalInfra() ? prop("test.local.pg.password", PASSWORD) : PASSWORD;
    }

    public static String host() {
        if (useLocalInfra()) {
            return prop("test.local.pg.host", "127.0.0.1");
        }
        return ensureContainer().getHost();
    }

    public static int port() {
        if (useLocalInfra()) {
            return Integer.parseInt(prop("test.local.pg.port", "55432"));
        }
        return ensureContainer().getMappedPort(5432);
    }

    private static String adminDatabase() {
        return useLocalInfra() ? prop("test.local.pg.adminDb", "it_hub") : "it_hub";
    }

    private static PostgreSQLContainer ensureContainer() {
        PostgreSQLContainer container = postgresContainer;
        if (container != null && container.isRunning()) {
            return container;
        }
        synchronized (CONTAINER_LOCK) {
            if (postgresContainer == null) {
                postgresContainer = new PostgreSQLContainer("postgres:16-alpine")
                    .withDatabaseName("it_hub")
                    .withUsername(USERNAME)
                    .withPassword(PASSWORD)
                    .withCommand("postgres",
                        "-c", "fsync=off",
                        "-c", "synchronous_commit=off",
                        "-c", "full_page_writes=off",
                        "-c", "max_connections=300")
                    .withReuse(true);
            }
            if (!postgresContainer.isRunning()) {
                postgresContainer.start();
            }
            return postgresContainer;
        }
    }

    public synchronized void start() {
        if (ready) return;
        if (!useLocalInfra()) {
            ensureContainer();
        }
        try (Connection admin = admin()) {
            var stale = new ArrayList<String>();
            try (var ps = admin.prepareStatement("SELECT datname FROM pg_database WHERE datname LIKE ?")) {
                ps.setString(1, prefix.replace("_", "\\_") + "%");
                try (var rows = ps.executeQuery()) {
                    while (rows.next()) stale.add(rows.getString(1));
                }
            }
            for (String database : stale) {
                if (!database.startsWith(prefix)) throw new IllegalStateException("Unsafe database cleanup target");
                execute(admin, "DROP DATABASE IF EXISTS " + identifier(database) + " WITH (FORCE)");
            }
            execute(admin, "CREATE DATABASE " + identifier(template));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create PG test template " + template
                + (useLocalInfra() ? " on local PG " + host() + ":" + port() : ""), e);
        }
        try {
            schema.initialize(jdbcUrl(template));
            if (seedSql != null && !seedSql.isBlank()) {
                try (Connection connection = connect(template)) {
                    execute(connection, seedSql);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot initialize PG test template " + template, e);
        }
        ready = true;
    }

    public synchronized void prepare(Class<?> testClass, boolean fromTemplate) {
        start();
        Binding previous = bindings.get(testClass);
        if (previous != null) {
            if (previous.fromTemplate() != fromTemplate) {
                throw new IllegalStateException("Inconsistent prepare/register schema mode: " + testClass.getName());
            }
            return;
        }
        String database = databaseName(testClass.getName());
        create(database, fromTemplate);
        bindings.put(testClass, new Binding(database, fromTemplate));
    }

    public void register(DynamicPropertyRegistry registry, Class<?> testClass) {
        register(registry, testClass, true);
    }

    public void register(DynamicPropertyRegistry registry, Class<?> testClass, boolean fromTemplate) {
        prepare(testClass, fromTemplate);
        registry.add("spring.datasource.url", () -> jdbcUrl(testClass));
        registry.add("spring.datasource.username", PgTestInfra::username);
        registry.add("spring.datasource.password", PgTestInfra::password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    /** Prepares the per-fork shared database cloned once from the initialized template. */
    public synchronized void prepareShared() {
        start();
        if (sharedReady) {
            return;
        }
        create(sharedDatabase, true);
        sharedReady = true;
    }

    /** Registers the per-fork shared database so compatible Spring contexts can reuse one context. */
    public void registerShared(DynamicPropertyRegistry registry) {
        prepareShared();
        registry.add("spring.datasource.url", this::sharedJdbcUrl);
        registry.add("spring.datasource.username", PgTestInfra::username);
        registry.add("spring.datasource.password", PgTestInfra::password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    public synchronized String sharedJdbcUrl() {
        prepareShared();
        return jdbcUrl(sharedDatabase);
    }

    /**
     * Resets all user tables in the shared database (preserving {@code flyway_schema_history}) and
     * re-applies {@code seedSql} so the next test class observes the exact same initial state as a
     * fresh template clone without restarting the Spring context or connection pool.
     */
    public synchronized void resetShared() {
        prepareShared();
        resetDatabase(jdbcUrl(sharedDatabase), username(), password(), seedSql);
    }

    public static void resetDatabase(String jdbcUrl, String user, String pass, String seedSql) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, user, pass)) {
            List<String> tables = new ArrayList<>();
            try (var ps = connection.prepareStatement(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public' "
                    + "AND tablename <> 'flyway_schema_history' ORDER BY tablename");
                 var rs = ps.executeQuery()) {
                while (rs.next()) {
                    tables.add(identifier(rs.getString(1)));
                }
            }
            if (!tables.isEmpty()) {
                execute(connection, "TRUNCATE TABLE " + String.join(", ", tables) + " RESTART IDENTITY CASCADE");
            }
            if (seedSql != null && !seedSql.isBlank()) {
                execute(connection, seedSql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot reset shared PG database " + jdbcUrl, e);
        }
    }

    public synchronized String jdbcUrl(Class<?> testClass) {
        Binding binding = bindings.get(testClass);
        if (binding == null) throw new IllegalStateException("Unregistered test class: " + testClass.getName());
        return jdbcUrl(binding.database());
    }

    public synchronized String createStandaloneDatabase(String nameHint) {
        start();
        String database = databaseName(nameHint);
        create(database, false);
        return jdbcUrl(database);
    }

    private void create(String database, boolean fromTemplate) {
        try (Connection admin = admin()) {
            execute(admin, "DROP DATABASE IF EXISTS " + identifier(database) + " WITH (FORCE)");
            execute(admin, "CREATE DATABASE " + identifier(database)
                + (fromTemplate ? " TEMPLATE " + identifier(template) : ""));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create isolated PG database " + database, e);
        }
    }

    private Connection admin() throws SQLException {
        return connect(adminDatabase());
    }

    private Connection connect(String database) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(database), username(), password());
    }

    private String jdbcUrl(String database) {
        return "jdbc:postgresql://" + host() + ":" + port()
            + "/" + database + "?stringtype=unspecified";
    }

    private String databaseName(String hint) {
        String readable = hint.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (readable.isEmpty()) throw new IllegalArgumentException("Empty test database name");
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(hint.getBytes(StandardCharsets.UTF_8)), 0, 6);
            return prefix + readable.substring(0, Math.min(25, readable.length())) + "_" + hash;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static SchemaInitializer rawDdl(Path ddl) {
        return jdbcUrl -> {
            try (Connection connection = DriverManager.getConnection(jdbcUrl, username(), password());
                 Statement statement = connection.createStatement()) {
                statement.execute(Files.readString(ddl, StandardCharsets.UTF_8));
            } catch (SQLException | IOException e) {
                throw new IllegalStateException("Cannot load original test schema " + ddl, e);
            }
        };
    }

    private static String prop(String key, String fallback) {
        String value = System.getProperty(key);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String identifier(String name) {
        return '"' + name.replace("\"", "\"\"") + '"';
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
