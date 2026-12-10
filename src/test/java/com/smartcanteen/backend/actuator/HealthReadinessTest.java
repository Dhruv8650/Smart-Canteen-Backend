package com.smartcanteen.backend.actuator;

import com.smartcanteen.backend.controller.HealthController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.data.redis.RedisHealthIndicator;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.jdbc.DataSourceHealthIndicator;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisServerCommands;

import javax.sql.DataSource;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.boot.actuate.health.Status.DOWN;
import static org.springframework.boot.actuate.health.Status.UP;

class HealthReadinessTest {

    @Test
    void readinessConfigurationIncludesDependenciesAndHidesDetails() throws Exception {
        Properties properties = new Properties();
        try (InputStream stream = getClass().getClassLoader()
                .getResourceAsStream("application.properties")) {
            properties.load(stream);
        }

        assertEquals("livenessState", properties.getProperty(
                "management.endpoint.health.group.liveness.include"
        ));
        assertEquals("readinessState,db,redis", properties.getProperty(
                "management.endpoint.health.group.readiness.include"
        ));
        assertEquals("never", properties.getProperty(
                "management.endpoint.health.show-details"
        ));
    }

    @Test
    void postgresIndicatorReportsHealthyDatabase() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(0)).thenReturn(true);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");

        Health health = new DataSourceHealthIndicator(dataSource).health();

        assertEquals(UP, health.getStatus());
    }

    @Test
    void postgresIndicatorReportsUnavailableDatabase() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection())
                .thenThrow(new SQLException("database unavailable"));

        Health health = new DataSourceHealthIndicator(dataSource).health();

        assertEquals(DOWN, health.getStatus());
    }

    @Test
    void redisIndicatorReportsHealthyRedis() {
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        RedisConnection connection = mock(RedisConnection.class);
        RedisServerCommands serverCommands = mock(RedisServerCommands.class);
        Properties info = new Properties();
        info.setProperty("redis_version", "7");
        when(factory.getConnection()).thenReturn(connection);
        when(connection.serverCommands()).thenReturn(serverCommands);
        when(serverCommands.info()).thenReturn(info);

        Health health = new RedisHealthIndicator(factory).health();

        assertEquals(UP, health.getStatus());
    }

    @Test
    void redisIndicatorReportsUnavailableRedis() {
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        when(factory.getConnection())
                .thenThrow(new IllegalStateException("Redis unavailable"));

        Health health = new RedisHealthIndicator(factory).health();

        assertEquals(DOWN, health.getStatus());
    }

    @Test
    void legacyHealthEndpointRemainsMinimalAndCompatible() {
        assertEquals("OK", new HealthController().health());
    }
}
