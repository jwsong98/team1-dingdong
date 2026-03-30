package com.ddbb.dingdong.infrastructure.stress.seed;

import java.time.LocalDate;

public enum StressScenarioProfile {
    PEAK("peak", 3, 24, 8, 1200, 1, 2, 30, 0.20d, 0.40d),
    SATURATION("saturation", 1, 4, 8, 3000, 1, 2, 45, 0.20d, 0.40d);

    private static final int BUS_CAPACITY = 15;

    private final String key;
    private final int schoolCount;
    private final int scheduleCount;
    private final int busStopsPerSchedule;
    private final int loadUserCount;
    private final int hotSchedulesPerSchool;
    private final int hotBusStopsPerSchedule;
    private final int baseDateOffsetDays;
    private final double preReservedMinRatio;
    private final double preReservedMaxRatio;

    StressScenarioProfile(
            String key,
            int schoolCount,
            int scheduleCount,
            int busStopsPerSchedule,
            int loadUserCount,
            int hotSchedulesPerSchool,
            int hotBusStopsPerSchedule,
            int baseDateOffsetDays,
            double preReservedMinRatio,
            double preReservedMaxRatio
    ) {
        this.key = key;
        this.schoolCount = schoolCount;
        this.scheduleCount = scheduleCount;
        this.busStopsPerSchedule = busStopsPerSchedule;
        this.loadUserCount = loadUserCount;
        this.hotSchedulesPerSchool = hotSchedulesPerSchool;
        this.hotBusStopsPerSchedule = hotBusStopsPerSchedule;
        this.baseDateOffsetDays = baseDateOffsetDays;
        this.preReservedMinRatio = preReservedMinRatio;
        this.preReservedMaxRatio = preReservedMaxRatio;
    }

    public static StressScenarioProfile from(String value) {
        for (StressScenarioProfile profile : values()) {
            if (profile.key.equalsIgnoreCase(value)) {
                return profile;
            }
        }
        throw new IllegalArgumentException("Unsupported stress seed profile: " + value);
    }

    public String key() {
        return key;
    }

    public int schoolCount() {
        return schoolCount;
    }

    public int scheduleCount() {
        return scheduleCount;
    }

    public int busStopsPerSchedule() {
        return busStopsPerSchedule;
    }

    public int loadUserCount() {
        return loadUserCount;
    }

    public int hotSchedulesPerSchool() {
        return hotSchedulesPerSchool;
    }

    public int hotBusStopsPerSchedule() {
        return hotBusStopsPerSchedule;
    }

    public LocalDate baseStartDate() {
        return LocalDate.now().plusDays(baseDateOffsetDays);
    }

    public String namespace() {
        return "stress_" + key;
    }

    public int busCapacity() {
        return BUS_CAPACITY;
    }

    public int preReservedSeats(java.util.Random random) {
        double ratio = preReservedMinRatio + (preReservedMaxRatio - preReservedMinRatio) * random.nextDouble();
        return Math.max(1, (int) Math.round(BUS_CAPACITY * ratio));
    }
}
