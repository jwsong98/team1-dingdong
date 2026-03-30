package com.ddbb.dingdong.domain.reservation.service;

import com.ddbb.dingdong.domain.reservation.service.error.ReservationErrors;
import com.ddbb.dingdong.domain.transportation.entity.BusSchedule;
import com.ddbb.dingdong.domain.transportation.repository.BusScheduleQueryRepository;
import com.ddbb.dingdong.domain.transportation.repository.projection.BusScheduleIdAndReservedSeatsProjection;
import com.ddbb.dingdong.domain.transportation.service.BusErrors;
import com.ddbb.dingdong.infrastructure.cache.SimpleCache;
import com.ddbb.dingdong.infrastructure.lock.StoppableSemaphore;
import com.ddbb.dingdong.infrastructure.stress.metrics.ReservationStressInvariantMonitor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationConcurrencyManager {
    private static final int BUS_CAPACITY = 15;
    private final SimpleCache cache;
    private final BusScheduleQueryRepository busScheduleQueryRepository;
    private final ReservationStressInvariantMonitor invariantMonitor;
    private static final int EXPIRATION_TIME_MINUTES = 5;
    private static final int EXPIRATION_TIME_DAYS = 2;
    
    private static final String CACHE_ID_BUS_SCHEDULE = "busSchedule";
    private static final String CACHE_ID_USER = "user";

    @EventListener(ApplicationReadyEvent.class)
    protected void init() {
        List<BusScheduleIdAndReservedSeatsProjection> projections = busScheduleQueryRepository.queryReadyBusSchedules();
        for (BusScheduleIdAndReservedSeatsProjection projection : projections) {
            int remainingSeats = BUS_CAPACITY - projection.getReservedSeats();
            cache.put(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", projection.getBusScheduleId()), new StoppableSemaphore(remainingSeats, true), Duration.ofDays(EXPIRATION_TIME_DAYS));
            invariantMonitor.registerSchedule(projection.getBusScheduleId(), BUS_CAPACITY, projection.getReservedSeats(), remainingSeats);
        }
    }

    public void initReservationData(BusSchedule busSchedule) {
        cache.put(String.format(CACHE_ID_BUS_SCHEDULE + ":%d",busSchedule.getId()), new StoppableSemaphore(busSchedule.getRemainingSeats(), true), Duration.ofDays(EXPIRATION_TIME_DAYS));
        invariantMonitor.registerSchedule(
                busSchedule.getId(),
                BUS_CAPACITY,
                BUS_CAPACITY - busSchedule.getRemainingSeats(),
                busSchedule.getRemainingSeats()
        );
    }

    public void addUserToTimeLimitCache(Long userId, Long busScheduleId) {
        Long previousBusScheduleId = getUserInCache(userId);
        cache.put(String.format(CACHE_ID_USER + ":%d", userId), busScheduleId, () -> expireReservationWindow(busScheduleId), Duration.ofMinutes(EXPIRATION_TIME_MINUTES));
        if (previousBusScheduleId == null) {
            invariantMonitor.recordTokenIssued(busScheduleId, getRemainingSeats(busScheduleId));
        }
    }

    public boolean acquireSemaphore(Long userId, Long busScheduleId) {
        Long cachedBusScheduleId = getUserInCache(userId);

        if(busScheduleId.equals(cachedBusScheduleId)) {
            return true;
        } else if (cachedBusScheduleId != null) {
            removeUserWithReleaseSemaphore(userId);
        }

        StoppableSemaphore semaphore = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        try {
            if (semaphore == null || semaphore.isStopped()) {
                throw ReservationErrors.EXPIRED_RESERVATION_DATE.toException();
            } else if (!semaphore.tryAcquire()) {
                throw new InterruptedException();
            }
            return true;
        } catch (InterruptedException e) {
            throw BusErrors.NO_SEATS.toException();
        }
    }

    public void releaseSemaphore(Long busScheduleId) {
        StoppableSemaphore semaphore = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        if (semaphore != null) {
            semaphore.release();
            invariantMonitor.recordSemaphoreReleased(busScheduleId, semaphore.availablePermits());
        }
    }

    public Long getUserInCache(Long userId) {
        Object value = cache.get(String.format(CACHE_ID_USER + ":%d", userId));
        if (value != null) return (Long) value;
        return null;
    }

    public Long removeUserWithReleaseSemaphore(Long userId) {
        Object value = cache.removeWithTask(String.format(CACHE_ID_USER + ":%d", userId));
        if (value != null) return (Long) value;
        return null;
    }

    public Long removeUser(Long userId) {
        Long removedBusScheduleId = removeUserWithoutMetrics(userId);
        if (removedBusScheduleId != null) {
            invariantMonitor.recordInFlightAbandoned(removedBusScheduleId);
        }
        return removedBusScheduleId;
    }

    public Long removeUserWithoutMetrics(Long userId) {
        Object value = cache.remove(String.format(CACHE_ID_USER + ":%d", userId));
        if (value != null) return (Long) value;
        return null;
    }

    public void lockBusSchedule(Long busScheduleId) {
        StoppableSemaphore lock = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        lock.stop();
    }

    public boolean isSemaphoreAvailable(Long busScheduleId) {
        StoppableSemaphore semaphore = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        return semaphore != null && !semaphore.isStopped();
    }

    public void removeSemaphore(Long busScheduleId) {
        cache.remove(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        invariantMonitor.recordSemaphoreReleased(busScheduleId, 0);
    }

    public void removeSemaphoreSilently(Long busScheduleId) {
        cache.remove(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        invariantMonitor.unregisterSchedule(busScheduleId);
    }

    public int getRemainingSeats(Long busScheduleId) {
        StoppableSemaphore semaphore = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        return semaphore.availablePermits();
    }

    public Integer getRemainingSeatsOrNull(Long busScheduleId) {
        StoppableSemaphore semaphore = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        return semaphore == null ? null : semaphore.availablePermits();
    }

    private void expireReservationWindow(Long busScheduleId) {
        StoppableSemaphore semaphore = (StoppableSemaphore) cache.get(String.format(CACHE_ID_BUS_SCHEDULE + ":%d", busScheduleId));
        if (semaphore == null) {
            invariantMonitor.recordReservationExpired(busScheduleId, 0);
            return;
        }
        semaphore.release();
        invariantMonitor.recordReservationExpired(busScheduleId, semaphore.availablePermits());
    }
}
