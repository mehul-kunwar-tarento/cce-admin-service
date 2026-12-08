package org.openphc.cce.admin.e2e.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the local Postgres (port 5434), to check what a call really wrote. Scenarios only read through this class;
 * every change goes through the API.
 */
public final class Db {

	private static final String URL_START = "jdbc:postgresql://localhost:5434/";

	/** How many rows: the first column of a SELECT count(*). Parameters fill the ? marks in order. */
	public long count(String sql, Object... params) {
		List<String> values = column(sql, params);
		return Long.parseLong(values.get(0));
	}

	/** The first column of every row, as text, in the order the query returns them. */
	public List<String> column(String sql, Object... params) {
		String url = URL_START + LocalEnv.get("POSTGRES_DB");
		try (Connection connection = DriverManager.getConnection(url, LocalEnv.get("POSTGRES_USER"),
				LocalEnv.get("POSTGRES_PASSWORD")); PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < params.length; i++) {
				statement.setObject(i + 1, params[i]);
			}
			List<String> values = new ArrayList<>();
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					values.add(rows.getString(1));
				}
			}
			return values;
		} catch (SQLException e) {
			throw new IllegalStateException("Query failed: " + sql + " → " + e.getMessage(), e);
		}
	}
}
