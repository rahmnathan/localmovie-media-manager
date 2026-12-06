package com.github.rahmnathan.localmovie.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

@Controller
public class MediaWebController {

    // Serves index.html for SPA client-side routing.
    // Excludes /localmovie, /admin API prefixes, static resources, and swagger-ui via regex.
    // More specific API controller paths take precedence regardless.
    @RequestMapping(
            method = {RequestMethod.GET, RequestMethod.HEAD, RequestMethod.OPTIONS},
            value = { "/", "/{segment:(?!localmovie$|admin$|built$|cast$|swagger-ui$|v3$)[\\w\\-]+}", "/{segment:(?!localmovie|admin|built|cast|swagger-ui|v3)[\\w\\-]+}/{*path}" }
    )
    public String index() {
        return "index.html";
    }
}