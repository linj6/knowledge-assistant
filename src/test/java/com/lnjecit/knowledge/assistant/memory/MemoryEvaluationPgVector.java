package com.lnjecit.knowledge.assistant.memory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleBiFunction;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

final class MemoryEvaluationPgVector implements AutoCloseable, ToDoubleBiFunction<float[], float[]> {
    private final PostgreSQLContainer database = new PostgreSQLContainer(DockerImageName.parse(
                            "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
                    .asCompatibleSubstituteFor("postgres"))
            .withImagePullPolicy(image -> false);
    private final Map<List<float[]>, Double> scores = new HashMap<>();
    private Connection connection;

    void start() throws SQLException {
        database.start();
        connection = DriverManager.getConnection(database.getJdbcUrl(), database.getUsername(), database.getPassword());
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION vector");
        }
    }

    @Override
    public double applyAsDouble(float[] query, float[] memory) {
        // 冻结向量不修改。相同向量对在阈值扫描及 S4 复用 pgvector 的原始打分。
        return scores.computeIfAbsent(List.of(query, memory), pair -> score(pair.get(0), pair.get(1)));
    }

    private double score(float[] query, float[] memory) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 - (?::vector <=> ?::vector)")) {
            statement.setString(1, Arrays.toString(query));
            statement.setString(2, Arrays.toString(memory));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw new IllegalStateException("Missing pgvector score");
                double score = result.getDouble(1);
                if (result.wasNull() || !Double.isFinite(score))
                    throw new IllegalStateException("Invalid pgvector score");
                return score;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("pgvector replay failed", failure);
        }
    }

    @Override
    public void close() throws SQLException {
        try {
            if (connection != null) connection.close();
        } finally {
            database.close();
        }
    }
}
