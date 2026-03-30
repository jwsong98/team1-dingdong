package com.ddbb.dingdong.infrastructure.stress.seed;

import java.time.LocalDateTime;
import java.util.List;

public record StressManifest(
        String profile,
        long randomSeed,
        double hotScheduleRatio,
        String defaultPassword,
        LocalDateTime generatedAt,
        List<ScheduleTarget> schedules,
        List<LoadUser> users
) {
    public record ScheduleTarget(
            Long schoolId,
            Long busScheduleId,
            List<Long> busStopIds,
            List<Long> hotBusStopIds,
            int expectedSeats,
            int preReservedSeats,
            boolean hot
    ) {
    }

    public record LoadUser(
            String email,
            Long schoolId,
            Long busScheduleId,
            Long busStopId,
            int expectedSeats
    ) {
    }
}
