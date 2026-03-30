package com.ddbb.dingdong.infrastructure.stress.metrics;

import com.ddbb.dingdong.application.exception.APIException;
import com.ddbb.dingdong.domain.common.exception.DomainException;
import com.ddbb.dingdong.domain.common.exception.ErrorInfo;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class ReservationStressTelemetry {
    private static final Set<String> EXPIRED_CODES = Set.of(
            "EXPIRED",
            "EXPIRED_RESERVATION_DATE",
            "EXCEEDED_RESERVATION_DATE",
            "EXCEEDED_RESERVATION_DEADLINE"
    );
    private static final Set<String> DUPLICATE_CODES = Set.of(
            "ALREADY_USED",
            "ALREADY_HAS_SAME_RESERVATION"
    );

    private final MeterRegistry meterRegistry;
    private final boolean enabled;

    public ReservationStressTelemetry(MeterRegistry meterRegistry, Environment environment) {
        this.meterRegistry = meterRegistry;
        this.enabled = environment.acceptsProfiles(Profiles.of("stress"));
    }

    public void recordRequestSuccess(Long userId, Long busScheduleId, int remainingSeats, long startedAtNanos) {
        record("request", userId, busScheduleId, "SUCCESS", remainingSeats, 0L, startedAtNanos, null);
    }

    public void recordRequestFailure(Long userId, Long busScheduleId, Integer remainingSeats, long startedAtNanos, Exception exception) {
        record("request", userId, busScheduleId, resolveResultCode(exception), remainingSeats, 0L, startedAtNanos, exception);
    }

    public void recordConfirmSuccess(Long userId, Long busScheduleId, int remainingSeats, long tokenAgeMs, long startedAtNanos) {
        record("confirm", userId, busScheduleId, "SUCCESS", remainingSeats, tokenAgeMs, startedAtNanos, null);
    }

    public void recordConfirmFailure(Long userId, Long busScheduleId, Integer remainingSeats, long tokenAgeMs, long startedAtNanos, Exception exception) {
        record("confirm", userId, busScheduleId, resolveResultCode(exception), remainingSeats, tokenAgeMs, startedAtNanos, exception);
    }

    private void record(
            String phase,
            Long userId,
            Long busScheduleId,
            String resultCode,
            Integer remainingSeats,
            long tokenAgeMs,
            long startedAtNanos,
            Exception exception
    ) {
        if (!enabled) {
            return;
        }
        long waitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
        String timerName = "request".equals(phase)
                ? "dingdong.reservation.request.latency"
                : "dingdong.reservation.confirm.latency";
        String counterName = "request".equals(phase)
                ? "dingdong.reservation.request.outcome"
                : "dingdong.reservation.confirm.outcome";
        Timer.builder(timerName)
                .description("Latency of reservation stress request flow")
                .tag("resultCode", resultCode)
                .publishPercentiles(0.5, 0.95, 0.99)
                .publishPercentileHistogram()
                .register(meterRegistry)
                .record(Duration.ofMillis(waitMs));
        Counter.builder(counterName)
                .description("Outcome counts for reservation stress flow")
                .tag("resultCode", resultCode)
                .register(meterRegistry)
                .increment();

        boolean expired = EXPIRED_CODES.contains(resultCode);
        boolean duplicate = DUPLICATE_CODES.contains(resultCode);
        String userKey = hashUserKey(userId);
        if (exception == null) {
            log.info("event=reservation_stress phase={} busScheduleId={} userKey={} resultCode={} remainingSeats={} expired={} duplicate={} tokenAgeMs={} waitMs={}",
                    phase, busScheduleId, userKey, resultCode, remainingSeats, expired, duplicate, tokenAgeMs, waitMs);
            return;
        }
        log.info("event=reservation_stress phase={} busScheduleId={} userKey={} resultCode={} remainingSeats={} expired={} duplicate={} tokenAgeMs={} waitMs={} message={}",
                phase, busScheduleId, userKey, resultCode, remainingSeats, expired, duplicate, tokenAgeMs, waitMs, exception.getMessage());
    }

    private String resolveResultCode(Exception exception) {
        Throwable current = exception;
        while (current.getCause() != null && !(current instanceof DomainException)) {
            current = current.getCause();
        }
        if (current instanceof DomainException domainException) {
            return domainException.error.getCode();
        }
        if (current instanceof APIException apiException && apiException.error != null) {
            return apiException.error.getCode();
        }
        if (current instanceof ErrorInfo errorInfo) {
            return errorInfo.getCode();
        }
        return "UNKNOWN_ERROR";
    }

    private String hashUserKey(Long userId) {
        if (userId == null) {
            return "anonymous";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(String.valueOf(userId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            return "hash_error";
        }
    }
}
