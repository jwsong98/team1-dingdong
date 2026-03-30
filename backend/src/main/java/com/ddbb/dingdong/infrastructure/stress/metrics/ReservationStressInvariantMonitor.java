package com.ddbb.dingdong.infrastructure.stress.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Component
public class ReservationStressInvariantMonitor {
    private final MeterRegistry meterRegistry;
    private final boolean enabled;
    private final Map<Long, Integer> capacityBySchedule = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> confirmedBySchedule = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> inflightBySchedule = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> remainingBySchedule = new ConcurrentHashMap<>();
    private final Set<Long> registeredGaugeSchedules = ConcurrentHashMap.newKeySet();
    private final Set<String> confirmedTokens = ConcurrentHashMap.newKeySet();
    private final Counter overbookCounter;
    private final Counter duplicateConfirmCounter;
    private final Counter seatLeakCounter;
    private final Counter ttlExpiredCounter;

    public ReservationStressInvariantMonitor(MeterRegistry meterRegistry, Environment environment) {
        this.meterRegistry = meterRegistry;
        this.enabled = environment.acceptsProfiles(Profiles.of("stress"));
        this.overbookCounter = Counter.builder("dingdong.reservation.invariant.overbooked")
                .description("Counts detected overbook violations during stress runs")
                .register(meterRegistry);
        this.duplicateConfirmCounter = Counter.builder("dingdong.reservation.invariant.duplicate_confirm_success")
                .description("Counts duplicate confirmation success violations during stress runs")
                .register(meterRegistry);
        this.seatLeakCounter = Counter.builder("dingdong.reservation.invariant.seat_leak")
                .description("Counts seat accounting mismatches during stress runs")
                .register(meterRegistry);
        this.ttlExpiredCounter = Counter.builder("dingdong.cache.ttl.expired")
                .description("Counts reservation TTL expirations during stress runs")
                .register(meterRegistry);
    }

    public void registerSchedule(Long busScheduleId, int capacity, int confirmedSeats, int remainingSeats) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        capacityBySchedule.put(busScheduleId, capacity);
        confirmedBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).set(confirmedSeats);
        inflightBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).set(0);
        AtomicInteger remaining = remainingBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger());
        remaining.set(remainingSeats);
        registerGauge(busScheduleId, remaining);
        evaluate(busScheduleId);
    }

    public void recordTokenIssued(Long busScheduleId, int remainingSeats) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        remainingBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).set(remainingSeats);
        inflightBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).incrementAndGet();
        evaluate(busScheduleId);
    }

    public void recordSemaphoreReleased(Long busScheduleId, int remainingSeats) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        remainingBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).set(remainingSeats);
        evaluate(busScheduleId);
    }

    public void recordReservationExpired(Long busScheduleId, int remainingSeats) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        ttlExpiredCounter.increment();
        remainingBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).set(remainingSeats);
        inflightBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger())
                .updateAndGet(current -> Math.max(0, current - 1));
        evaluate(busScheduleId);
    }

    public void recordConfirmSuccess(String token, Long busScheduleId) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        if (token != null && !confirmedTokens.add(token)) {
            duplicateConfirmCounter.increment();
            log.warn("Duplicate confirmation success detected for token={}, busScheduleId={}", token, busScheduleId);
        }
        inflightBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger())
                .updateAndGet(current -> Math.max(0, current - 1));
        confirmedBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).incrementAndGet();
        evaluate(busScheduleId);
    }

    public void recordInFlightAbandoned(Long busScheduleId) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        inflightBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger())
                .updateAndGet(current -> Math.max(0, current - 1));
        evaluate(busScheduleId);
    }

    public void unregisterSchedule(Long busScheduleId) {
        if (!enabled || busScheduleId == null) {
            return;
        }
        capacityBySchedule.remove(busScheduleId);
        confirmedBySchedule.remove(busScheduleId);
        inflightBySchedule.remove(busScheduleId);
        AtomicInteger remaining = remainingBySchedule.remove(busScheduleId);
        if (remaining != null) {
            remaining.set(0);
        }
    }

    private void registerGauge(Long busScheduleId, AtomicInteger remaining) {
        if (!registeredGaugeSchedules.add(busScheduleId)) {
            return;
        }
        Gauge.builder("dingdong.cache.semaphore.remaining", remaining, AtomicInteger::get)
                .description("Tracks remaining permits in the reservation semaphore")
                .tag("busScheduleId", String.valueOf(busScheduleId))
                .register(meterRegistry);
    }

    private void evaluate(Long busScheduleId) {
        int capacity = capacityBySchedule.getOrDefault(busScheduleId, 15);
        int confirmed = confirmedBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).get();
        int inflight = inflightBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).get();
        int remaining = remainingBySchedule.computeIfAbsent(busScheduleId, ignored -> new AtomicInteger()).get();

        if (confirmed > capacity) {
            overbookCounter.increment();
            log.warn("Overbook invariant violated: busScheduleId={}, confirmed={}, capacity={}",
                    busScheduleId, confirmed, capacity);
        }
        if (remaining + confirmed + inflight != capacity) {
            seatLeakCounter.increment();
            log.warn("Seat accounting invariant violated: busScheduleId={}, remaining={}, confirmed={}, inflight={}, capacity={}",
                    busScheduleId, remaining, confirmed, inflight, capacity);
        }
    }
}
