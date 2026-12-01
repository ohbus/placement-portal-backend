import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Objects;

import org.flywaydb.core.Flyway;

/** Applies service migrations and grants only DML access to the runtime role. */
public final class MigrationRunner {
    private MigrationRunner() {
    }

    public static void main(String[] args) throws Exception {
        String url = required("FLYWAY_URL");
        String user = required("FLYWAY_USER");
        String password = required("FLYWAY_PASSWORD");
        String runtimeRole = required("RUNTIME_DB_ROLE");
        RuntimeException failure = null;
        for (int attempt = 1; attempt <= 30; attempt++) {
            try {
                Flyway.configure()
                        .dataSource(url, user, password)
                        .locations(System.getenv().getOrDefault("FLYWAY_LOCATIONS", "classpath:db/migration"))
                        .load()
                        .migrate();
                failure = null;
                break;
            } catch (RuntimeException exception) {
                failure = exception;
                Thread.sleep(2_000L);
            }
        }
        if (failure != null) {
            throw failure;
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            String role = safeIdentifier(runtimeRole);
            statement.execute("revoke create on schema public from public");
            statement.execute("grant usage on schema public to \"" + role + "\"");
            statement.execute("grant select, insert, update, delete, references on all tables in schema public to \"" + role + "\"");
            statement.execute("grant usage, select, update on all sequences in schema public to \"" + role + "\"");
            statement.execute("alter default privileges grant select, insert, update, delete, references on tables to \"" + role + "\"");
            statement.execute("alter default privileges grant usage, select, update on sequences to \"" + role + "\"");
        }
    }

    private static String required(String name) {
        return Objects.requireNonNull(System.getenv(name), name + " is required");
    }

    private static String safeIdentifier(String value) {
        if (!value.matches("[a-z_][a-z0-9_]*")) {
            throw new IllegalArgumentException("invalid database role");
        }
        return value;
    }
}
