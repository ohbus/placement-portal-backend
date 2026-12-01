package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.Clock;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class PrivacyControllerRouteTest {
    @Test
    void advertisesEveryTypedPrivacyRoute() {
        Set<String> routes = Set.of(
                "/privacy/verifications",
                "/privacy/requests/access",
                "/privacy/requests/portability",
                "/privacy/requests/rectification",
                "/privacy/requests/restriction",
                "/privacy/requests/objection",
                "/privacy/requests/erasure-anonymization",
                "/privacy/consents/withdraw",
                "/admin/privacy/requests/{requestId}/approve",
                "/admin/privacy/requests/{requestId}/reject",
                "/admin/privacy/requests/{requestId}/export",
                "/admin/privacy/notices",
                "/admin/privacy/policies",
                "/admin/privacy/retention-policies",
                "/admin/privacy/holds",
                "/admin/privacy/transfers",
                "/admin/privacy/processing-activities",
                "/admin/privacy/dpias",
                "/admin/privacy/breaches",
                "/admin/privacy/data-inventory",
                "/admin/privacy/consent-records");
        Set<String> declared = Set.of(PrivacyController.class.getDeclaredMethods()).stream()
                .flatMap(method -> routePaths(method).stream())
                .collect(Collectors.toSet());
        assertTrue(declared.containsAll(routes), () -> "missing privacy routes: " + difference(routes, declared));
    }

    @Test
    void routeAdaptersTranslateRuntimeDenialsToProblemResponses() {
        PrivacyController controller = new PrivacyController(
                new PrivacyRuntimeService(null, Clock.systemUTC(), "configured-source"));
        PrivacyDtos.RequestCommand request = new PrivacyDtos.RequestCommand(UUID.randomUUID(), UUID.randomUUID());
        PrivacyDtos.AdminCommand admin = new PrivacyDtos.AdminCommand(UUID.randomUUID());
        PrivacyDtos.GovernanceCommand governance = new PrivacyDtos.GovernanceCommand(UUID.randomUUID(), Map.of());
        UUID id = UUID.randomUUID();
        assertUnauthorized(controller.verify(new PrivacyDtos.VerificationCommand(UUID.randomUUID(), id), "verify-key", null, null));
        assertUnauthorized(controller.access(request, "access-key", null, null));
        assertUnauthorized(controller.portability(request, "port-key", null, null));
        assertUnauthorized(controller.rectification(request, "rect-key", null, null));
        assertUnauthorized(controller.restriction(request, "restrict-key", null, null));
        assertUnauthorized(controller.objection(request, "object-key", null, null));
        assertUnauthorized(controller.erasure(request, "erase-key", null, null));
        assertUnauthorized(controller.withdrawConsent(new PrivacyDtos.ConsentWithdrawalCommand(
                UUID.randomUUID(), UUID.randomUUID(), "placement"), "withdraw-key", null, null));
        assertUnauthorized(controller.status(id, null, null));
        assertUnauthorized(controller.approve(id, admin, "approve-key", "review", null, null));
        assertUnauthorized(controller.reject(id, admin, "reject-key", "review", null, null));
        assertUnauthorized(controller.export(id, new PrivacyDtos.ExportCommand(admin.institutionId(), "JSON"),
                "export-key", "review", null, null));
        assertUnauthorized(controller.download(id, UUID.randomUUID(), "capability", null, null));
        assertUnauthorized(controller.notices(governance, "notice-key", "review", null, null));
        assertUnauthorized(controller.policies(governance, "policy-key", "review", null, null));
        assertUnauthorized(controller.retentionPolicies(governance, "retention-key", "review", null, null));
        assertUnauthorized(controller.holds(governance, "hold-key-2", "review", null, null));
        assertUnauthorized(controller.transfers(governance, "transfer-key", "review", null, null));
        assertUnauthorized(controller.processingActivities(governance, "processing-key", "review", null, null));
        assertUnauthorized(controller.dpias(governance, "dpia-key-1", "review", null, null));
        assertUnauthorized(controller.breaches(governance, "breach-key", "review", null, null));
        assertUnauthorized(controller.dataInventory(governance, "inventory-key", "review", null, null));
        assertUnauthorized(controller.consentRecords(governance, "consent-key", "review", null, null));

        // Exercise the caller-supplied correlation path on every adapter.
        UUID correlationId = UUID.randomUUID();
        assertUnauthorized(controller.verify(new PrivacyDtos.VerificationCommand(UUID.randomUUID(), id), "verify-key-2", correlationId, null));
        assertUnauthorized(controller.access(request, "access-key-2", correlationId, null));
        assertUnauthorized(controller.portability(request, "port-key-2", correlationId, null));
        assertUnauthorized(controller.rectification(request, "rect-key-2", correlationId, null));
        assertUnauthorized(controller.restriction(request, "restrict-key-2", correlationId, null));
        assertUnauthorized(controller.objection(request, "object-key-2", correlationId, null));
        assertUnauthorized(controller.erasure(request, "erase-key-2", correlationId, null));
        assertUnauthorized(controller.withdrawConsent(new PrivacyDtos.ConsentWithdrawalCommand(
                UUID.randomUUID(), UUID.randomUUID(), "placement"), "withdraw-key-2", correlationId, null));
        assertUnauthorized(controller.status(id, correlationId, null));
        assertUnauthorized(controller.approve(id, admin, "approve-key-2", "review", correlationId, null));
        assertUnauthorized(controller.reject(id, admin, "reject-key-2", "review", correlationId, null));
        assertUnauthorized(controller.export(id, new PrivacyDtos.ExportCommand(admin.institutionId(), "JSON"),
                "export-key-2", "review", correlationId, null));
        assertUnauthorized(controller.download(id, UUID.randomUUID(), "capability", correlationId, null));
        assertUnauthorized(controller.notices(governance, "notice-key-2", "review", correlationId, null));
        assertUnauthorized(controller.policies(governance, "policy-key-2", "review", correlationId, null));
        assertUnauthorized(controller.retentionPolicies(governance, "retention-key-2", "review", correlationId, null));
        assertUnauthorized(controller.holds(governance, "hold-key-3", "review", correlationId, null));
        assertUnauthorized(controller.transfers(governance, "transfer-key-2", "review", correlationId, null));
        assertUnauthorized(controller.processingActivities(governance, "processing-key-2", "review", correlationId, null));
        assertUnauthorized(controller.dpias(governance, "dpia-key-2", "review", correlationId, null));
        assertUnauthorized(controller.breaches(governance, "breach-key-2", "review", correlationId, null));
        assertUnauthorized(controller.dataInventory(governance, "inventory-key-2", "review", correlationId, null));
        assertUnauthorized(controller.consentRecords(governance, "consent-key-2", "review", correlationId, null));
    }

    private static void assertUnauthorized(HttpResponse<?> response) {
        assertTrue(response.getStatus().getCode() == 401 || response.getStatus().getCode() == 403);
    }

    private static Set<String> routePaths(Method method) {
        Set<String> paths = new HashSet<>();
        for (Post post : method.getAnnotationsByType(Post.class)) {
            paths.add(post.value());
        }
        for (Get get : method.getAnnotationsByType(Get.class)) {
            paths.add(get.value());
        }
        return paths;
    }

    private static Set<String> difference(Set<String> expected, Set<String> actual) {
        Set<String> missing = new HashSet<>(expected);
        missing.removeAll(actual);
        return missing;
    }
}
