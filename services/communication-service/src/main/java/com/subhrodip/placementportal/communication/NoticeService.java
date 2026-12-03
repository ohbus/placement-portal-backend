package com.subhrodip.placementportal.communication;

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micronaut.data.connection.annotation.Connectable;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Singleton
@Connectable
public class NoticeService {
    static final int MAX_ATTEMPTS = 3;

    private final NoticeRepository repository;
    private final AudienceResolver audienceResolver;
    private final DeliveryAdapter mailpitAdapter;
    private final DeliveryAdapter smsAdapter;
    private final DeliveryMetrics metrics;

    public NoticeService(NoticeRepository repository, AudienceResolver audienceResolver,
                         @Named("mailpit") DeliveryAdapter mailpitAdapter,
                         @Named("local-sms") DeliveryAdapter smsAdapter,
                         DeliveryMetrics metrics) {
        this.repository = repository;
        this.audienceResolver = audienceResolver;
        this.mailpitAdapter = mailpitAdapter;
        this.smsAdapter = smsAdapter;
        this.metrics = metrics;
    }

    NoticeService(NoticeRepository repository, AudienceResolver audienceResolver,
                  DeliveryAdapter mailpitAdapter, DeliveryAdapter smsAdapter) {
        this(repository, audienceResolver, mailpitAdapter, smsAdapter,
                new DeliveryMetrics(new PrometheusMeterRegistry(PrometheusConfig.DEFAULT)));
    }

    public NoticeView publish(Authentication authentication, String idempotencyKey, String correlationId,
                              String reason, String mfa, NoticeCommand command) {
        return publish(authentication, idempotencyKey, correlationId, null, reason, mfa, command);
    }

    public NoticeView publish(Authentication authentication, String idempotencyKey, String correlationId,
                              String traceparent, String reason, String mfa, NoticeCommand command) {
        NoticeAuthorization.requireOperator(authentication, command == null ? null : command.institutionId(), reason, mfa);
        NoticeValidator.validate(idempotencyKey, correlationId, command);
        NoticeValidator.validateTraceparent(traceparent);
        Optional<StoredNotice> prior = repository.findByIdempotency(command.institutionId(), idempotencyKey);
        String fingerprint = NoticeValidator.fingerprint(command);
        if (prior.isPresent()) {
            if (!fingerprint.equals(prior.get().fingerprint())) {
                throw new NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT);
            }
            return view(prior.get());
        }

        List<RecipientCommand> resolved = audienceResolver.resolve(command);
        NoticeCommand resolvedCommand = new NoticeCommand(command.institutionId(), command.templateName(),
                command.templateVersion(), command.audience(), command.subject(), command.body(), resolved);
        NoticeValidator.validate(idempotencyKey, correlationId, resolvedCommand);
        StoredNotice notice = new StoredNotice(UUID.randomUUID(), resolvedCommand.institutionId(), idempotencyKey,
                NoticeValidator.fingerprint(resolvedCommand), resolvedCommand.templateName(),
                resolvedCommand.templateVersion(), resolvedCommand.audience(), resolvedCommand.subject(),
                resolvedCommand.body(), NoticeState.PENDING, UUID.fromString(correlationId),
                traceparent, authentication.getName(), Instant.now(), resolved.stream()
                .map(recipient -> new StoredRecipient(UUID.randomUUID(), recipient.subjectReference(), recipient.channel(),
                        recipient.destination(), DeliveryState.PENDING, 0, null)).toList());
        try {
            repository.insert(notice);
        } catch (NoticeException exception) {
            if (exception.code() != NoticeException.Code.IDEMPOTENCY_CONFLICT) {
                throw exception;
            }
            StoredNotice concurrent = repository.findByIdempotency(notice.institutionId(), idempotencyKey)
                    .orElseThrow(() -> new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE));
            if (!notice.fingerprint().equals(concurrent.fingerprint())) {
                throw exception;
            }
            return view(concurrent);
        }
        appendAudit(notice, authentication.getName(), "NOTICE_PUBLISHED", "SUCCESS", reason);
        metrics.record("published");
        for (StoredRecipient recipient : notice.recipients()) {
            deliver(notice, recipient, false, authentication.getName(), reason);
        }
        return view(repository.findById(notice.institutionId(), notice.noticeId()).orElseThrow(
                () -> new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE)));
    }

    public NoticeView find(Authentication authentication, UUID institutionId, UUID noticeId, String reason, String mfa) {
        NoticeAuthorization.requireOperator(authentication, institutionId, reason, mfa);
        StoredNotice notice = repository.findById(institutionId, noticeId)
                .orElseThrow(() -> new NoticeException(NoticeException.Code.NOT_FOUND));
        appendAudit(notice, authentication.getName(), "NOTICE_VIEWED", "SUCCESS", reason);
        return view(notice);
    }

    public NoticeView replay(Authentication authentication, UUID institutionId, UUID noticeId, String reason, String mfa) {
        return replay(authentication, institutionId, noticeId, null, reason, mfa);
    }

    public NoticeView replay(Authentication authentication, UUID institutionId, UUID noticeId,
                             String idempotencyKey, String reason, String mfa) {
        NoticeAuthorization.requireOperator(authentication, institutionId, reason, mfa);
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 128)) {
            throw new NoticeException(NoticeException.Code.INVALID_REQUEST);
        }
        StoredNotice notice = repository.findById(institutionId, noticeId)
                .orElseThrow(() -> new NoticeException(NoticeException.Code.NOT_FOUND));
        if (idempotencyKey != null) {
            if (repository.replayRecorded(institutionId, noticeId, idempotencyKey)) {
                return view(notice);
            }
            try {
                repository.recordReplay(institutionId, noticeId, idempotencyKey);
            } catch (NoticeException exception) {
                if (exception.code() != NoticeException.Code.IDEMPOTENCY_CONFLICT) {
                    throw exception;
                }
                return view(notice);
            }
        }
        appendAudit(notice, authentication.getName(), "NOTICE_REPLAY_REQUESTED", "SUCCESS", reason);
        for (StoredRecipient recipient : notice.recipients()) {
            if (recipient.state() == DeliveryState.SENT) {
                continue;
            }
            deliver(notice, recipient, true, authentication.getName(), reason);
        }
        return view(repository.findById(institutionId, noticeId).orElseThrow(
                () -> new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE)));
    }

    public List<DeliveryAuditView> searchAudit(Authentication authentication, UUID institutionId,
                                               String correlationId, String traceparent,
                                               int limit, int offset, String reason, String mfa) {
        NoticeAuthorization.requireOperator(authentication, institutionId, reason, mfa);
        if (limit < 1 || limit > 100 || offset < 0 || correlationId == null || correlationId.isBlank()) {
            throw new NoticeException(NoticeException.Code.INVALID_REQUEST);
        }
        final UUID correlation;
        try {
            correlation = UUID.fromString(correlationId);
        } catch (IllegalArgumentException exception) {
            throw new NoticeException(NoticeException.Code.INVALID_REQUEST, exception);
        }
        NoticeValidator.validateTraceparent(traceparent);
        String previous = repository.latestIntegrityHash(institutionId);
        String material = previous + "|NOTICE_AUDIT_SEARCHED|SUCCESS|" + correlation;
        repository.appendAudit(new AuditEntry(UUID.randomUUID(), institutionId, null, authentication.getName(),
                "NOTICE_AUDIT_SEARCHED", "SUCCESS", reason, correlation, traceparent, Instant.now(), previous,
                digest(material)));
        metrics.record("audit_search");
        return repository.searchAudit(institutionId, limit, offset).stream().map(DeliveryAuditView::from).toList();
    }

    private void deliver(StoredNotice notice, StoredRecipient recipient, boolean replay,
                         String actor, String reason) {
        if (recipient.state() == DeliveryState.SENT) {
            return;
        }
        int attempts = replay ? 0 : recipient.attempts();
        DeliveryAdapter adapter = recipient.channel() == NoticeChannel.EMAIL ? mailpitAdapter : smsAdapter;
        while (attempts < MAX_ATTEMPTS) {
            attempts++;
            try {
                String externalReference = adapter.send(notice.noticeId(),
                        new RecipientCommand(recipient.subjectReference(), recipient.channel(), recipient.destination()),
                        notice.subject(), notice.body());
                repository.recordAttempt(notice.noticeId(), recipient.recipientId(), DeliveryState.SENT, attempts,
                        externalReference);
                metrics.record("sent");
                appendAudit(notice, actor, "DELIVERY_SENT", "SUCCESS", reason);
                return;
            } catch (NoticeException exception) {
                if (exception.code() != NoticeException.Code.ADAPTER_UNAVAILABLE) {
                    throw exception;
                }
                DeliveryState state = attempts == MAX_ATTEMPTS ? DeliveryState.DLQ : DeliveryState.FAILED;
                repository.recordAttempt(notice.noticeId(), recipient.recipientId(), state, attempts, null);
                metrics.record("retry");
                metrics.record(state == DeliveryState.DLQ ? "dlq" : "failed");
                if (state == DeliveryState.DLQ) {
                    appendAudit(notice, actor, "DELIVERY_DLQ", "FAILED", reason);
                    return;
                }
            }
        }
    }

    private void appendAudit(StoredNotice notice, String actor, String action, String outcome, String reason) {
        String previous = repository.latestIntegrityHash(notice.institutionId());
        String material = previous + "|" + notice.noticeId() + "|" + action + "|" + outcome + "|" + reason;
        AuditEntry entry = new AuditEntry(UUID.randomUUID(), notice.institutionId(), notice.noticeId(), actor, action,
                outcome, reason, notice.correlationId(), notice.traceparent(), Instant.now(), previous, digest(material));
        repository.appendAudit(entry);
    }

    private static NoticeView view(StoredNotice notice) {
        int sent = (int) notice.recipients().stream().filter(recipient -> recipient.state() == DeliveryState.SENT).count();
        int failed = (int) notice.recipients().stream().filter(recipient -> recipient.state() == DeliveryState.FAILED).count();
        int dlq = (int) notice.recipients().stream().filter(recipient -> recipient.state() == DeliveryState.DLQ).count();
        NoticeState state = dlq > 0 ? NoticeState.DLQ
                : failed > 0 ? NoticeState.PARTIAL
                : sent == notice.recipients().size() ? NoticeState.SENT : NoticeState.PENDING;
        return new NoticeView(notice.noticeId(), notice.institutionId(), notice.templateName(), notice.templateVersion(),
                state, notice.recipients().size(), sent, failed, dlq, notice.correlationId(), notice.createdAt());
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }

}
