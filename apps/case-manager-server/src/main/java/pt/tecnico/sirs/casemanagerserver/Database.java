package pt.tecnico.sirs.casemanagerserver;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The case database. Settings: DB_URL (the case-manager-database VM, verifying its
 * certificate), DB_USER (case_manager), DB_PASSWORD.
 */
final class Database {

    private final String url;
    private final String user;
    private final String password;

    private Database(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    static Database fromEnvironment() {
        var env = System.getenv();
        String ca =
            env.getOrDefault("TLS_DIR", "/etc/crimebytelab/tls") +
            "/infra-ca.pem";
        String password = env.get("DB_PASSWORD");
        if (password == null) {
            throw new IllegalStateException("DB_PASSWORD is not set");
        }
        return new Database(
            env.getOrDefault(
                "DB_URL",
                "jdbc:postgresql://10.10.50.22:5432/cases?sslmode=verify-full&sslrootcert=" +
                    ca
            ),
            env.getOrDefault("DB_USER", "case_manager"),
            password
        );
    }

    interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    /** All or nothing: any exception rolls the work back. */
    <T> T transaction(Work<T> work) throws SQLException {
        try (
            var connection = DriverManager.getConnection(url, user, password)
        ) {
            connection.setAutoCommit(false);
            // closing without a commit rolls back
            T result = work.run(connection);
            connection.commit();
            return result;
        }
    }

    /** Rows as column name to value; times as ISO-8601 text. */
    static List<Map<String, Object>> query(
        Connection connection,
        String sql,
        Object... values
    ) throws SQLException {
        try (
            var statement = prepare(connection, sql, values);
            var result = statement.executeQuery()
        ) {
            var columns = result.getMetaData();
            var rows = new ArrayList<Map<String, Object>>();
            while (result.next()) {
                var row = new LinkedHashMap<String, Object>();
                for (int i = 1; i <= columns.getColumnCount(); i++) {
                    Object value = result.getObject(i);
                    row.put(
                        columns.getColumnLabel(i),
                        value instanceof Timestamp time
                            ? time.toInstant().toString()
                            : value
                    );
                }
                rows.add(row);
            }
            return rows;
        }
    }

    static int update(
        Connection connection,
        String sql,
        Object... values
    ) throws SQLException {
        try (var statement = prepare(connection, sql, values)) {
            return statement.executeUpdate();
        }
    }

    private static PreparedStatement prepare(
        Connection connection,
        String sql,
        Object[] values
    ) throws SQLException {
        var statement = connection.prepareStatement(sql);
        for (int i = 0; i < values.length; i++) {
            statement.setObject(i + 1, values[i]);
        }
        return statement;
    }
}
