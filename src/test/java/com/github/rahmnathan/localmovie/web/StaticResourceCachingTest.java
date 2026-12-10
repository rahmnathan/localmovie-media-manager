package com.github.rahmnathan.localmovie.web;

import com.github.rahmnathan.localmovie.BaseIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StaticResourceCachingTest extends BaseIntegrationTest {

    private final MockMvc mockMvc;

    @Autowired
    StaticResourceCachingTest(WebApplicationContext context) {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void staticResourcesAreRevalidatedAndNotDatedByTheImageTimestamp() throws Exception {
        // The container image dates every file 1980-01-01; a Last-Modified header would let browsers
        // keep stale webapp bundles across deploys.
        mockMvc.perform(get("/main.css"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-cache")))
                .andExpect(header().doesNotExist("Last-Modified"));
    }
}
