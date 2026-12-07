package com.subhrodip.placementportal.admin

import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import java.io.IOException
import java.nio.charset.StandardCharsets

@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
internal class AdminUiController {
    @Get(uri = "/", produces = [MediaType.TEXT_HTML])
    fun index(): HttpResponse<String> = indexResponse()

    @Get(uri = "/admin/{path:.*}", produces = [MediaType.TEXT_HTML])
    fun deepLink(@PathVariable path: String): HttpResponse<String> =
        if (path.contains('.')) HttpResponse.notFound() else indexResponse()

    @Get(uri = "/admin.js", produces = ["application/javascript"])
    fun script(): HttpResponse<String> = assetResponse("/static/admin.js", "application/javascript")

    @Get(uri = "/admin.css", produces = [MediaType.TEXT_CSS])
    fun stylesheet(): HttpResponse<String> = assetResponse("/static/admin.css", MediaType.TEXT_CSS)

    @Get(uri = "/{asset:.*\\.js}", produces = ["application/javascript"])
    fun bundledScript(@PathVariable asset: String): HttpResponse<String> = assetResponse("/static/${safeAsset(asset, ".js")}", "application/javascript")

    @Get(uri = "/{asset:.*\\.css}", produces = [MediaType.TEXT_CSS])
    fun bundledStylesheet(@PathVariable asset: String): HttpResponse<String> = assetResponse("/static/${safeAsset(asset, ".css")}", MediaType.TEXT_CSS)

    private fun indexResponse() = assetResponse("/static/index.html", MediaType.TEXT_HTML)

    internal fun assetResponse(resource: String, mediaType: String): HttpResponse<String> = try {
        val stream = AdminUiController::class.java.getResourceAsStream(resource) ?: return HttpResponse.notFound()
        stream.use { HttpResponse.ok(String(it.readAllBytes(), StandardCharsets.UTF_8)).contentType(MediaType.of(mediaType)) }
    } catch (_: IOException) {
        HttpResponse.serverError()
    }

    private fun safeAsset(asset: String, suffix: String): String =
        if (Regex("[A-Za-z0-9._-]+${Regex.escape(suffix)}").matches(asset)) asset else "__missing__$suffix"
}
