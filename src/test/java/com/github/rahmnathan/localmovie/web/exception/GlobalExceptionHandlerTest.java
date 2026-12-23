package com.github.rahmnathan.localmovie.web.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    @RestController
    static class TestController {
        @GetMapping(path = "/disconnected", produces = MediaType.IMAGE_JPEG_VALUE)
        byte[] disconnected() throws AsyncRequestNotUsableException {
            throw new AsyncRequestNotUsableException("Broken pipe");
        }

        @GetMapping("/broken")
        String broken() {
            throw new IllegalStateException("bug");
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void clientDisconnectIsNotAnError() throws Exception {
        mvc.perform(get("/disconnected")).andExpect(status().isOk()).andExpect(content().string(""));
    }

    @Test
    void otherErrorsAreStillReported() throws Exception {
        mvc.perform(get("/broken")).andExpect(status().isInternalServerError());
    }
}
