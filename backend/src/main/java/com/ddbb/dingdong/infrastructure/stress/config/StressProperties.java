package com.ddbb.dingdong.infrastructure.stress.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "stress")
public class StressProperties {
    private final Seed seed = new Seed();
    private final Report report = new Report();
    private final Target target = new Target();

    @Getter
    @Setter
    public static class Seed {
        private String profile = "peak";
        private boolean reset = true;
        private long randomSeed = 20260330L;
    }

    @Getter
    @Setter
    public static class Report {
        private String outputDir = "build/stress/reports";
    }

    @Getter
    @Setter
    public static class Target {
        private double hotScheduleRatio = 0.65d;
    }
}
