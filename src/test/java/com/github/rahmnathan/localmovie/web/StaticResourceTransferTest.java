package com.github.rahmnathan.localmovie.web;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs against the real web server, because compression happens there and could drop the ETag. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StaticResourceTransferTest extends BaseIntegrationTest {

    @TestConfiguration
    static class OpenStaticFiles {
        @Bean
        @Order(0)
        SecurityFilterChain openStaticFiles(HttpSecurity http) throws Exception {
            // Same headers as the real chain: Spring Security must leave the Cache-Control of the files alone
            return http.securityMatcher("/main.css", "/imdb.png")
                    .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                    .build();
        }
    }

    @Value("${local.server.port}")
    private int port;

    @Test
    void textIsCompressedAndNotSentAgainWhenUnchanged() throws Exception {
        HttpResponse<byte[]> plain = get("/main.css", "Accept-Encoding", "identity");
        HttpResponse<byte[]> first = get("/main.css", "Accept-Encoding", "gzip");
        String etag = first.headers().firstValue("ETag").orElseThrow();

        assertEquals("gzip", first.headers().firstValue("Content-Encoding").orElse(null));
        assertTrue(first.body().length < plain.body().length / 2);
        assertEquals("no-cache", first.headers().firstValue("Cache-Control").orElse(null));

        HttpResponse<byte[]> second = get("/main.css", "Accept-Encoding", "gzip", "If-None-Match", etag);
        assertEquals(304, second.statusCode());
        assertEquals(0, second.body().length);

        assertEquals(200, get("/main.css", "If-None-Match", "W/\"older-release\"").statusCode());
    }

    @Test
    void imagesAreNotCompressed() throws Exception {
        assertTrue(get("/imdb.png", "Accept-Encoding", "gzip").headers().firstValue("Content-Encoding").isEmpty());
    }

    private HttpResponse<byte[]> get(String path, String... headers) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).headers(headers).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
        }
    }
}
