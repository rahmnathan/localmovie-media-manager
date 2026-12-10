package com.github.rahmnathan.localmovie.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Static webapp files must be revalidated on every load. The buildpack image stamps every file 1980-01-01, so
 * Last-Modified never changes between deploys: browsers cached bundle.js heuristically for years and got 304s
 * after each deploy, mixing an old bundle.js with new webpack chunks (the player crashed with
 * "a[e] is not a function"). Replaces Spring Boot's default "/**" static handler, which backs off when this
 * pattern is registered.
 */
@Configuration
public class StaticResourceConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.noCache())
                .setUseLastModified(false);
    }
}
