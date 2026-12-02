package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.security.annotation.Secured;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
final class AdminUiController {
    @Get(uri = "/", produces = MediaType.TEXT_HTML)
    HttpResponse<String> index() {
        return indexResponse();
    }

    @Get(uri = "/admin/{path:.*}", produces = MediaType.TEXT_HTML)
    HttpResponse<String> deepLink(@PathVariable String path) {
        if (path.contains(".")) {
            return HttpResponse.notFound();
        }
        return indexResponse();
    }

    @Get(uri = "/admin.js", produces = "application/javascript")
    HttpResponse<String> script() {
        return assetResponse("/static/admin.js", "application/javascript");
    }

    @Get(uri = "/admin.css", produces = MediaType.TEXT_CSS)
    HttpResponse<String> stylesheet() {
        return assetResponse("/static/admin.css", MediaType.TEXT_CSS);
    }

    @Get(uri = "/{asset:.*\\.js}", produces = "application/javascript")
    HttpResponse<String> bundledScript(@PathVariable String asset) {
        return assetResponse("/static/" + safeAsset(asset, ".js"), "application/javascript");
    }

    @Get(uri = "/{asset:.*\\.css}", produces = MediaType.TEXT_CSS)
    HttpResponse<String> bundledStylesheet(@PathVariable String asset) {
        return assetResponse("/static/" + safeAsset(asset, ".css"), MediaType.TEXT_CSS);
    }

    private HttpResponse<String> indexResponse() {
        return assetResponse("/static/index.html", MediaType.TEXT_HTML);
    }

    HttpResponse<String> assetResponse(String resource, String mediaType) {
        try (InputStream stream = AdminUiController.class.getResourceAsStream(resource)) {
            if (stream == null) {
                return HttpResponse.notFound();
            }
            return HttpResponse.ok(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                    .contentType(MediaType.of(mediaType));
        } catch (IOException exception) {
            return HttpResponse.serverError();
        }
    }

    private static String safeAsset(String asset, String suffix) {
        return asset.matches("[A-Za-z0-9._-]+\\" + suffix) ? asset : "__missing__" + suffix;
    }
}
