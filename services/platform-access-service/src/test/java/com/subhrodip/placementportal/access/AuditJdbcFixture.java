package com.subhrodip.placementportal.access;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.lang.reflect.InvocationHandler;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class AuditJdbcFixture {
    final List<String> sql = new ArrayList<>();
    final List<Map<Integer, Object>> bindings = new ArrayList<>();
    final List<List<Map<String, Object>>> queries = new ArrayList<>();
    boolean committed;
    boolean fail;
    int queryIndex;

    DataSource dataSource() {
        return proxy(DataSource.class, (object, method, args) -> {
            if (method.getName().equals("getConnection")) {
                if (fail) throw new SQLException("synthetic unavailable database");
                return connection();
            }
            return null;
        });
    }

    private Connection connection() {
        return proxy(Connection.class, (object, method, args) -> {
            if (method.getName().equals("commit")) committed = true;
            if (method.getName().equals("prepareStatement")) {
                sql.add((String) args[0]);
                Map<Integer, Object> values = new HashMap<>();
                bindings.add(values);
                return proxy(PreparedStatement.class, (statement, operation, parameters) -> {
                    if (operation.getName().startsWith("set")) values.put((Integer) parameters[0], parameters[1]);
                    if (operation.getName().equals("executeUpdate")) return 1;
                    if (operation.getName().equals("executeQuery")) {
                        List<Map<String, Object>> rows = queries.get(queryIndex++);
                        int[] index = {-1};
                        return proxy(ResultSet.class, (result, getter, arguments) -> {
                            if (getter.getName().equals("next")) return ++index[0] < rows.size();
                            if (getter.getName().startsWith("get")) {
                                Object value = rows.get(index[0]).get(arguments[0]);
                                if (getter.getName().equals("getInt")) return value == null ? 0 : ((Number) value).intValue();
                                if (getter.getName().equals("getLong")) return value == null ? 0L : ((Number) value).longValue();
                                if (getter.getName().equals("getString")) return value == null ? null : value.toString();
                                return value;
                            }
                            return null;
                        });
                    }
                    return null;
                });
            }
            return null;
        });
    }

    static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
