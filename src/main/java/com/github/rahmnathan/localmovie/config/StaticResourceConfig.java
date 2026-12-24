package com.github.rahmnathan.localmovie.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.util.DigestUtils;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Static webapp files must be revalidated on every load. The buildpack image stamps every file 1980-01-01, so
 * Last-Modified never changes between deploys: browsers cached bundle.js heuristically for years and got 304s
 * after each deploy, mixing an old bundle.js with new webpack chunks (the player crashed with
 * "a[e] is not a function"). Replaces Spring Boot's default "/**" static handler, which backs off when this
 * pattern is registered.
 * The ETag comes from the file's content, so an unchanged file is answered with an empty 304.
 */
@Configuration
public class StaticResourceConfig implements WebMvcConfigurer {

    /** Files in the image never change while the app runs. */
    private final Map<String, String> etags = new ConcurrentHashMap<>();

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.noCache())
                .setUseLastModified(false)
                .setEtagGenerator(this::etag);
    }

    /** Weak, because the same file is sent both compressed and uncompressed. */
    private String etag(Resource resource) {
        return etags.computeIfAbsent(resource.getDescription(), _ -> {
            try (InputStream content = resource.getInputStream()) {
                return "W/\"" + DigestUtils.md5DigestAsHex(content) + "\"";
            } catch (IOException _) {
                return null;
            }
        });
    }
}
