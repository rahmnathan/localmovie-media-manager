package com.github.rahmnathan.localmovie.media.omdb;

import com.github.rahmnathan.localmovie.config.ServiceConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MediaProviderRuntimeTest {

    private HttpServer server;

    private MediaProvider providerReturning(String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        ServiceConfig config = new ServiceConfig();
        ServiceConfig.OmdbConfig omdb = new ServiceConfig.OmdbConfig();
        omdb.setApiKey("test");
        config.setOmdb(omdb);
        return new MediaProvider(config, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void returnsRuntime() throws Exception {
        MediaProvider provider = providerReturning("{\"Runtime\":\"22 min\",\"Response\":\"True\"}");
        assertEquals(22, provider.getRuntimeMinutes("tt0000001"));
    }

    @Test
    void malformedJsonIsTreatedAsNotFound() throws Exception {
        // Shape of OMDb's real tt21601996 response: \\" ends the string early.
        MediaProvider provider = providerReturning(
                "{\"Title\":\"Rick: A Mort Well Lived\",\"Plot\":\"must do a \\u003ca class=\\\\\"ipc-md-link\\\\\" href=\\\\\"/title/tt0095016/\\\\\"\\u003eDie Hard\",\"Runtime\":\"22 min\",\"Response\":\"True\"}");
        assertThrows(MediaNotFoundException.class, () -> provider.getRuntimeMinutes("tt21601996"));
    }

    @Test
    void limitErrorIsNotTreatedAsNotFound() throws Exception {
        MediaProvider provider = providerReturning("{\"Response\":\"False\",\"Error\":\"Request limit reached!\"}");
        MediaProviderException e = assertThrows(MediaProviderException.class, () -> provider.getRuntimeMinutes("tt0000001"));
        assertFalse(e instanceof MediaNotFoundException);
        assertInstanceOf(MediaProviderException.class, e);
    }
}
