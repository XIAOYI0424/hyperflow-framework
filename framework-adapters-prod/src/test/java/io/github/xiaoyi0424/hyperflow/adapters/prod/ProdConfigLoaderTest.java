package io.github.xiaoyi0424.hyperflow.adapters.prod;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class ProdConfigLoaderTest {

    private static final String CONFIG = """
            {
              "shards": [{"url": "jdbc:hsqldb:mem:prodtest", "user": "sa", "password": ""}],
              "useReplicaReads": true,
              "redis": {"host": "127.0.0.1", "port": 6379, "timeoutMs": 1500},
              "nacos": {"baseUrl": "http://127.0.0.1:8848", "group": "G1", "tenant": "t1"},
              "event": {"endpointUrl": "http://127.0.0.1:9000/events", "timeoutMs": 2500},
              "shenYu": {"baseUrl": "http://127.0.0.1:9095", "token": "tk",
                         "upstream": "10.0.0.1:8080", "grayWeight": 30}
            }
            """;

    @Test
    void loadsConfigFromJsonAndCreatesJdbcDataSources(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("prod.json");
        Files.writeString(file, CONFIG, StandardCharsets.UTF_8);
        ProdRuntimeConfig config = ProdConfigLoader.load(file);

        assertEquals(1, config.shardDataSources().size());
        assertTrue(config.useReplicaReads());
        assertEquals("127.0.0.1", config.redisHost());
        assertEquals(6379, config.redisPort());
        assertEquals(1500, config.redisTimeoutMs());
        assertEquals("http://127.0.0.1:8848", config.nacosBaseUrl());
        assertEquals("G1", config.nacosGroup());
        assertEquals("t1", config.nacosTenant());
        assertEquals("http://127.0.0.1:9000/events", config.eventEndpointUrl());
        assertEquals(Duration.ofMillis(2500), config.eventTimeout());
        assertEquals("http://127.0.0.1:9095", config.shenYuBaseUrl());
        assertEquals("tk", config.shenYuToken());
        assertEquals("10.0.0.1:8080", config.shenYuUpstream());
        assertEquals(30, config.shenYuGrayWeight());

        DataSource ds = config.shardDataSources().get(0);
        assertTrue(ds.isWrapperFor(SimpleJdbcDataSource.class));
        assertSame(ds, ds.unwrap(SimpleJdbcDataSource.class));
        assertThrows(SQLException.class, () -> ds.unwrap(Integer.class));
        try (Connection c = ds.getConnection()) {
            assertNotNull(c);
        }
        try (Connection c = ds.getConnection("sa", "")) {
            assertNotNull(c);
        }
        ds.setLoginTimeout(5);
        assertEquals(5, ds.getLoginTimeout());
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        ds.setLogWriter(pw);
        assertSame(pw, ds.getLogWriter());
        assertThrows(SQLFeatureNotSupportedException.class, ds::getParentLogger);
    }

    @Test
    void defaultsAndInvalidConfigsAreHandled() {
        ProdRuntimeConfig defaults = ProdConfigLoader.parse("""
                {"shards": [{"url": "jdbc:hsqldb:mem:d"}],
                 "redis": {"host": "r"}, "nacos": {"baseUrl": "http://n"},
                 "event": {"endpointUrl": "http://e"}, "shenYu": {"baseUrl": "http://s"}}
                """);
        assertFalse(defaults.useReplicaReads());
        assertEquals(6379, defaults.redisPort());
        assertEquals(2000, defaults.redisTimeoutMs());
        assertEquals("DEFAULT_GROUP", defaults.nacosGroup());
        assertEquals(Duration.ofMillis(3000), defaults.eventTimeout());
        assertEquals("127.0.0.1:8080", defaults.shenYuUpstream());
        assertEquals(100, defaults.shenYuGrayWeight());

        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("not-json"));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("{}"));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("""
                {"shards": [{"user": "sa"}], "redis": {"host": "r"}, "nacos": {"baseUrl": "http://n"},
                 "event": {"endpointUrl": "http://e"}, "shenYu": {"baseUrl": "http://s"}}
                """));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("""
                {"shards": [{"url": "jdbc:hsqldb:mem:d"}], "redis": {}, "nacos": {"baseUrl": "http://n"},
                 "event": {"endpointUrl": "http://e"}, "shenYu": {"baseUrl": "http://s"}}
                """));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("""
                {"shards": [{"url": "jdbc:hsqldb:mem:d"}], "redis": {"host": "r"}, "nacos": {},
                 "event": {"endpointUrl": "http://e"}, "shenYu": {"baseUrl": "http://s"}}
                """));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("""
                {"shards": [{"url": "jdbc:hsqldb:mem:d"}], "redis": {"host": "r"},
                 "nacos": {"baseUrl": "http://n"}, "event": {}, "shenYu": {"baseUrl": "http://s"}}
                """));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("""
                {"shards": [{"url": "jdbc:hsqldb:mem:d"}], "redis": {"host": "r"},
                 "nacos": {"baseUrl": "http://n"}, "event": {"endpointUrl": "http://e"}, "shenYu": {}}
                """));
        assertThrows(IllegalArgumentException.class, () -> ProdConfigLoader.parse("""
                {"shards": [], "redis": {"host": "r"}, "nacos": {"baseUrl": "http://n"},
                 "event": {"endpointUrl": "http://e"}, "shenYu": {"baseUrl": "http://s"}}
                """));
    }
}
