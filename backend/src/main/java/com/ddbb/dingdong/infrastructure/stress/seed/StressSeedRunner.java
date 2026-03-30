package com.ddbb.dingdong.infrastructure.stress.seed;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("stress")
@RequiredArgsConstructor
public class StressSeedRunner implements ApplicationRunner {
    private final StressSeedService stressSeedService;

    @Override
    public void run(ApplicationArguments args) {
        StressManifest manifest = stressSeedService.prepareScenario();
        log.info("Stress scenario prepared: profile={}, users={}, schedules={}",
                manifest.profile(),
                manifest.users().size(),
                manifest.schedules().size());
    }
}
