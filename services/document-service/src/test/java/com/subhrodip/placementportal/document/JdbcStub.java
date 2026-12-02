package com.subhrodip.placementportal.document;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class JdbcStub {
    final Map<UUID, Row> rows = new HashMap<>();
    final List<String> audits = new ArrayList<>();
    final List<String> outbox = new ArrayList<>();
    boolean storageFailure;
    boolean failScanUpdate;
    boolean omitIntent;
    boolean rollbackFailure;
    boolean connectionFailure;

    DataSource dataSource() {
        return proxy(DataSource.class, (proxy, method, args) -> {
            if (method.getName().equals("getConnection")) {
                if (connectionFailure) {
                    throw new SQLException("synthetic connection failure");
                }
                return connection();
            }
            return defaultValue(method.getReturnType());
        });
    }

    private Connection connection() {
        return proxy(Connection.class, (proxy, method, args) -> {
            if (method.getName().equals("prepareStatement")) {
                return statement((String) args[0]);
            }
            if (method.getName().equals("rollback") && rollbackFailure) {
                throw new SQLException("synthetic rollback failure");
            }
            return defaultValue(method.getReturnType());
        });
    }

    private PreparedStatement statement(String sql) {
        Map<Integer, Object> parameters = new HashMap<>();
        return proxy(PreparedStatement.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "setObject", "setString", "setBoolean", "setInt" -> {
                    parameters.put((Integer) args[0], args[1]);
                    return null;
                }
                case "executeQuery" -> {
                    return resultSet(query(sql, parameters));
                }
                case "executeUpdate" -> {
                    return update(sql, parameters);
                }
                default -> {
                    return defaultValue(method.getReturnType());
                }
            }
        });
    }

    private List<Row> query(String sql, Map<Integer, Object> parameters) throws SQLException {
        if (sql.contains("intent_hash")) {
            if (omitIntent) {
                return List.of();
            }
            return rows.values().stream().filter(row -> row.institutionId.equals(parameters.get(1))
                    && row.idempotencyKey.equals(parameters.get(2))).toList();
        }
        if (sql.contains("idempotency_key")) {
            return rows.values().stream().filter(row -> row.institutionId.equals(parameters.get(1))
                    && row.idempotencyKey.equals(parameters.get(2))).toList();
        }
        UUID documentId = (UUID) parameters.get(1);
        UUID institutionId = (UUID) parameters.get(2);
        return rows.values().stream().filter(row -> row.documentId.equals(documentId)
                && row.institutionId.equals(institutionId)).toList();
    }

    private int update(String sql, Map<Integer, Object> parameters) throws SQLException {
        if (storageFailure || (failScanUpdate && sql.startsWith("update documents set state"))) {
            throw new SQLException("synthetic database failure");
        }
        if (sql.startsWith("insert into documents")) {
            Row row = new Row((UUID) parameters.get(1), (UUID) parameters.get(2), (String) parameters.get(3),
                    (String) parameters.get(4), (String) parameters.get(5), (String) parameters.get(6),
                    (String) parameters.get(7), DocumentState.PENDING_SCAN, (String) parameters.get(8),
                    (String) parameters.get(9), null);
            rows.put(row.documentId, row);
        } else if (sql.startsWith("update documents set state = 'FAILED'")) {
            Row row = rows.get(parameters.get(2));
            if (row != null) {
                row.state = DocumentState.FAILED;
                row.scanDetail = (String) parameters.get(1);
            }
        } else if (sql.startsWith("update documents set state")) {
            Row row = rows.get(parameters.get(3));
            if (row != null) {
                row.state = DocumentState.valueOf((String) parameters.get(1));
                row.scanDetail = (String) parameters.get(2);
            }
        } else if (sql.startsWith("insert into document_audit")) {
            audits.add((String) parameters.get(3) + ":" + parameters.get(4));
        } else if (sql.startsWith("insert into document_outbox")) {
            outbox.add((String) parameters.get(5));
        }
        return 1;
    }

    private ResultSet resultSet(List<Row> values) {
        return proxy(ResultSet.class, new ResultSetHandler(values));
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0D;
        if (type == float.class) return 0F;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return (char) 0;
        return null;
    }

    static final class Row {
        final UUID documentId;
        final UUID institutionId;
        final String ownerReference;
        final String filename;
        final String contentType;
        final String checksum;
        final String objectKey;
        final String idempotencyKey;
        final String intentHash;
        DocumentState state;
        String scanDetail;

        Row(UUID documentId, UUID institutionId, String ownerReference, String filename, String contentType,
            String checksum, String objectKey, DocumentState state, String idempotencyKey, String intentHash,
            String scanDetail) {
            this.documentId = documentId;
            this.institutionId = institutionId;
            this.ownerReference = ownerReference;
            this.filename = filename;
            this.contentType = contentType;
            this.checksum = checksum;
            this.objectKey = objectKey;
            this.state = state;
            this.idempotencyKey = idempotencyKey;
            this.intentHash = intentHash;
            this.scanDetail = scanDetail;
        }
    }

    private static final class ResultSetHandler implements InvocationHandler {
        private final List<Row> rows;
        private int index = -1;

        private ResultSetHandler(List<Row> rows) {
            this.rows = rows;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("next")) {
                return ++index < rows.size();
            }
            if (index < 0 || index >= rows.size()) {
                return defaultValue(method.getReturnType());
            }
            Row row = rows.get(index);
            if (method.getName().equals("getObject")) {
                if (args.length == 2) {
                    return value(row, (String) args[0]);
                }
                return value(row, args[0]);
            }
            if (method.getName().equals("getString")) {
                Object value = value(row, args[0]);
                return value == null ? null : value.toString();
            }
            return defaultValue(method.getReturnType());
        }

        private static Object value(Row row, Object key) {
            if (key instanceof Integer column) {
                return switch (column) {
                    case 1 -> row.intentHash;
                    default -> null;
                };
            }
            return switch ((String) key) {
                case "document_id" -> row.documentId;
                case "institution_id" -> row.institutionId;
                case "owner_reference" -> row.ownerReference;
                case "filename" -> row.filename;
                case "content_type" -> row.contentType;
                case "checksum_sha256" -> row.checksum;
                case "state" -> row.state.name();
                case "object_key" -> row.objectKey;
                case "intent_hash" -> row.intentHash;
                default -> null;
            };
        }
    }
}
