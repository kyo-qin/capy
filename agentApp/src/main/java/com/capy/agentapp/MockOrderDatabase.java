package com.capy.agentapp;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

final class MockOrderDatabase {

    private static final String URL = "jdbc:h2:mem:agent_app;DB_CLOSE_DELAY=-1";
    private static final int ORDER_ID = 1;

    void initialize() throws SQLException {
        try (Connection connection = connect();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE products (id INT PRIMARY KEY, price_cents INT NOT NULL)");
            statement.executeUpdate("CREATE TABLE order_items (order_id INT NOT NULL, product_id INT NOT NULL, "
                    + "PRIMARY KEY (order_id, product_id), FOREIGN KEY (product_id) REFERENCES products(id))");
            statement.executeUpdate("INSERT INTO products VALUES (1, 1250), (2, 2500), (3, 800), (4, 1450)");
            statement.executeUpdate("INSERT INTO order_items VALUES (1, 1), (1, 2), (1, 3), (1, 4)");
        }
    }

    int queryTotal() throws SQLException {
        String sql = "SELECT SUM(p.price_cents) FROM order_items i JOIN products p ON p.id = i.product_id "
                + "WHERE i.order_id = ?";
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, ORDER_ID);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    int queryTotalByItem() throws SQLException {
        // 逐项查询用于在请求 Trace 中复现 N+1。
        try (Connection connection = connect();
             PreparedStatement items = connection.prepareStatement("SELECT product_id FROM order_items WHERE order_id = ?");
             PreparedStatement product = connection.prepareStatement("SELECT price_cents FROM products WHERE id = ?")) {
            items.setInt(1, ORDER_ID);
            int total = 0;
            try (ResultSet result = items.executeQuery()) {
                while (result.next()) {
                    product.setInt(1, result.getInt("product_id"));
                    try (ResultSet price = product.executeQuery()) {
                        price.next();
                        total += price.getInt("price_cents");
                    }
                }
            }
            return total;
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(URL, "sa", "");
    }
}
