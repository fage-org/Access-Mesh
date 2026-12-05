package cn.ac.fage.accessmesh.e2e;

import org.flywaydb.core.Flyway;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Access schema on the E2E PostgreSQL container, built by the application's own Flyway migration. */
final class E2eAccessSchema {
    private E2eAccessSchema() {}

    /**
     * Runs the packaged {@code classpath:db/migration} scripts on the empty container database, the same
     * scripts and Flyway version the access-service subprocess carries. The subprocess then only validates
     * the migration history at boot, so JDBC environment seeds can keep running before it starts.
     */
    static void migrate(PostgreSQLContainer postgres) {
        Flyway.configure()
            .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
            .load().migrate();
    }
}
