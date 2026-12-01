package com.simon.ledger.config.mybatis;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** Stores ledger-scoped custom category lists as a stable JSON object. */
public class CustomCategoriesTypeHandler extends BaseTypeHandler<Map<String, List<String>>> {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, List<String>>> TYPE = new TypeReference<>() {};

    public static String toJson(Map<String, List<String>> value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception error) {
            throw new IllegalArgumentException("Invalid custom categories", error);
        }
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Map<String, List<String>> value, JdbcType type) throws SQLException {
        ps.setString(i, toJson(value));
    }

    @Override
    public Map<String, List<String>> getNullableResult(ResultSet rs, String name) throws SQLException {
        return read(rs.getString(name));
    }

    @Override
    public Map<String, List<String>> getNullableResult(ResultSet rs, int index) throws SQLException {
        return read(rs.getString(index));
    }

    @Override
    public Map<String, List<String>> getNullableResult(CallableStatement cs, int index) throws SQLException {
        return read(cs.getString(index));
    }

    private Map<String, List<String>> read(String value) throws SQLException {
        if (value == null) return null;
        try {
            return JSON.readValue(value, TYPE);
        } catch (Exception error) {
            throw new SQLException("Invalid stored custom categories", error);
        }
    }
}
