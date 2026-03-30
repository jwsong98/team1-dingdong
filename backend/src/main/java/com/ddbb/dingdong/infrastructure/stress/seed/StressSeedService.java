package com.ddbb.dingdong.infrastructure.stress.seed;

import com.ddbb.dingdong.domain.payment.entity.Wallet;
import com.ddbb.dingdong.domain.payment.repository.WalletRepository;
import com.ddbb.dingdong.domain.reservation.entity.Reservation;
import com.ddbb.dingdong.domain.reservation.entity.Ticket;
import com.ddbb.dingdong.domain.reservation.entity.vo.Direction;
import com.ddbb.dingdong.domain.reservation.entity.vo.ReservationStatus;
import com.ddbb.dingdong.domain.reservation.entity.vo.ReservationType;
import com.ddbb.dingdong.domain.reservation.service.ReservationConcurrencyManager;
import com.ddbb.dingdong.domain.transportation.entity.Bus;
import com.ddbb.dingdong.domain.transportation.entity.BusSchedule;
import com.ddbb.dingdong.domain.transportation.entity.BusStop;
import com.ddbb.dingdong.domain.transportation.entity.Line;
import com.ddbb.dingdong.domain.transportation.entity.Point;
import com.ddbb.dingdong.domain.transportation.entity.vo.OperationStatus;
import com.ddbb.dingdong.domain.transportation.repository.BusScheduleRepository;
import com.ddbb.dingdong.domain.user.entity.Home;
import com.ddbb.dingdong.domain.user.entity.School;
import com.ddbb.dingdong.domain.user.entity.Timetable;
import com.ddbb.dingdong.domain.user.entity.User;
import com.ddbb.dingdong.domain.user.entity.vo.Role;
import com.ddbb.dingdong.domain.user.repository.SchoolRepository;
import com.ddbb.dingdong.domain.user.repository.UserRepository;
import com.ddbb.dingdong.infrastructure.auth.encrypt.password.PasswordEncoder;
import com.ddbb.dingdong.infrastructure.stress.config.StressProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.datafaker.Faker;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class StressSeedService {
    private static final String DEFAULT_PASSWORD = "StressPass!123";
    private static final int WELCOME_BALANCE = 30000;

    private final StressProperties stressProperties;
    private final StressSeedRepository stressSeedRepository;
    private final SchoolRepository schoolRepository;
    private final UserRepository userRepository;
    private final WalletRepository walletRepository;
    private final BusScheduleRepository busScheduleRepository;
    private final PasswordEncoder passwordEncoder;
    private final ReservationConcurrencyManager reservationConcurrencyManager;
    private final ObjectMapper objectMapper;

    @Transactional
    public StressManifest prepareScenario() {
        StressScenarioProfile profile = StressScenarioProfile.from(stressProperties.getSeed().getProfile());
        String namespace = profile.namespace();
        if (stressProperties.getSeed().isReset()) {
            List<Long> scheduleIds = stressSeedRepository.findScenarioScheduleIds(namespace);
            scheduleIds.forEach(reservationConcurrencyManager::removeSemaphoreSilently);
            stressSeedRepository.deleteScenarioData(namespace, profile.baseStartDate());
        }

        ScenarioData scenarioData;
        if (stressSeedRepository.hasScenarioData(namespace)) {
            scenarioData = loadExistingScenario(profile);
        } else {
            scenarioData = seedFreshScenario(profile);
        }
        scenarioData.schedules.forEach(reservationConcurrencyManager::initReservationData);
        StressManifest manifest = buildManifest(profile, scenarioData.loadUsers, scenarioData.schedules);
        writeManifest(profile, manifest);
        return manifest;
    }

    private ScenarioData loadExistingScenario(StressScenarioProfile profile) {
        List<User> loadUsers = stressSeedRepository.loadUsers(profile.namespace());
        List<BusSchedule> schedules = stressSeedRepository.loadSchedules(profile.namespace());
        return new ScenarioData(loadUsers, schedules);
    }

    private ScenarioData seedFreshScenario(StressScenarioProfile profile) {
        Random random = new Random(stressProperties.getSeed().getRandomSeed());
        Faker faker = new Faker(new Locale("ko"), random);

        List<School> schools = createSchools(profile, faker, random);
        schools = schoolRepository.saveAll(schools);

        List<BusSchedule> schedules = createSchedules(profile, schools, faker, random);
        schedules = busScheduleRepository.saveAll(schedules);

        int preReservedUserCount = schedules.stream()
                .mapToInt(schedule -> profile.busCapacity() - schedule.getRemainingSeats())
                .sum();
        List<User> preUsers = createUsers(profile, schools, preReservedUserCount, "pre", faker, random);
        List<User> loadUsers = createUsers(profile, schools, profile.loadUserCount(), "load", faker, random);
        preUsers = userRepository.saveAll(preUsers);
        loadUsers = userRepository.saveAll(loadUsers);
        walletRepository.saveAll(createWallets(preUsers));
        walletRepository.saveAll(createWallets(loadUsers));

        List<Reservation> reservations = createPreReservedReservations(profile, schedules, preUsers);
        stressSeedRepository.saveReservations(reservations);

        return new ScenarioData(loadUsers, schedules);
    }

    private List<School> createSchools(StressScenarioProfile profile, Faker faker, Random random) {
        List<double[]> bases = List.of(
                new double[]{37.5665, 126.9780},
                new double[]{37.5519, 126.9918},
                new double[]{37.5796, 126.9770}
        );
        List<School> schools = new ArrayList<>();
        for (int index = 0; index < profile.schoolCount(); index++) {
            double[] base = bases.get(index % bases.size());
            School school = new School();
            school.setName(profile.namespace() + "_" + faker.address().cityName() + "대학교");
            school.setRoadNameAddress(faker.address().streetAddress());
            school.setLatitude(base[0] + randomOffset(random, 0.01d));
            school.setLongitude(base[1] + randomOffset(random, 0.01d));
            schools.add(school);
        }
        return schools;
    }

    private List<BusSchedule> createSchedules(StressScenarioProfile profile, List<School> schools, Faker faker, Random random) {
        List<BusSchedule> schedules = new ArrayList<>();
        int schedulesPerSchool = profile.scheduleCount() / profile.schoolCount();
        for (int schoolIndex = 0; schoolIndex < schools.size(); schoolIndex++) {
            School school = schools.get(schoolIndex);
            for (int localIndex = 0; localIndex < schedulesPerSchool; localIndex++) {
                boolean hot = localIndex < profile.hotSchedulesPerSchool();
                BusSchedule busSchedule = new BusSchedule();
                busSchedule.setSchoolId(school.getId());
                busSchedule.setBus(new Bus(profile.namespace() + "_" + (hot ? "hot" : "cold") + "_bus_" + schoolIndex + "_" + localIndex));
                busSchedule.setStatus(OperationStatus.READY);
                busSchedule.setStartDate(profile.baseStartDate().plusDays(localIndex / 2));
                busSchedule.setDirection(localIndex % 2 == 0 ? Direction.TO_SCHOOL : Direction.TO_HOME);

                LocalDateTime time = LocalDateTime.of(
                        profile.baseStartDate().plusDays(localIndex / 2),
                        localIndex % 2 == 0
                                ? LocalTime.of(8 + (localIndex / 4), 10 + (localIndex % 4) * 10)
                                : LocalTime.of(18, 0 + (localIndex % 4) * 10)
                );
                if (busSchedule.getDirection() == Direction.TO_SCHOOL) {
                    busSchedule.setArrivalTime(time);
                } else {
                    busSchedule.setDepartureTime(time);
                }

                int preReservedSeats = hot
                        ? profile.preReservedSeats(random)
                        : Math.max(0, profile.preReservedSeats(random) - 2);
                busSchedule.setRemainingSeats(Math.max(0, profile.busCapacity() - preReservedSeats));

                com.ddbb.dingdong.domain.transportation.entity.Path path = buildPath(profile, school, busSchedule, hot, localIndex, random, faker);
                busSchedule.setPath(path);
                schedules.add(busSchedule);
            }
        }
        return schedules;
    }

    private com.ddbb.dingdong.domain.transportation.entity.Path buildPath(
            StressScenarioProfile profile,
            School school,
            BusSchedule busSchedule,
            boolean hot,
            int scheduleIndex,
            Random random,
            Faker faker
    ) {
        com.ddbb.dingdong.domain.transportation.entity.Path path = new com.ddbb.dingdong.domain.transportation.entity.Path();
        path.setBusSchedule(busSchedule);
        path.setTotalMeter(6200d + scheduleIndex * 300d);
        path.setTotalSeconds(1800 + scheduleIndex * 90);

        Line line = new Line();
        line.setSequence(1);
        line.setTotalMeters(path.getTotalMeter().intValue());
        line.setTotalSeconds(path.getTotalSeconds());
        line.setPath(path);

        List<Point> points = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            points.add(new Point(
                    null,
                    index + 1,
                    school.getLatitude() + randomOffset(random, 0.02d) + index * 0.002d,
                    school.getLongitude() + randomOffset(random, 0.02d) + index * 0.002d,
                    line
            ));
        }
        line.setPoints(points);
        path.setLines(List.of(line));

        List<BusStop> stops = new ArrayList<>();
        for (int stopIndex = 0; stopIndex < profile.busStopsPerSchedule(); stopIndex++) {
            BusStop busStop = new BusStop();
            busStop.setPath(path);
            busStop.setSequence(stopIndex + 1);
            busStop.setRoadNameAddress(profile.namespace() + "_" + faker.address().streetAddress());
            busStop.setLatitude(school.getLatitude() + randomOffset(random, hot && stopIndex < profile.hotBusStopsPerSchedule() ? 0.008d : 0.015d) - stopIndex * 0.001d);
            busStop.setLongitude(school.getLongitude() + randomOffset(random, hot && stopIndex < profile.hotBusStopsPerSchedule() ? 0.008d : 0.015d) - stopIndex * 0.001d);
            busStop.setLocationId(100000L + scheduleIndex * 100L + stopIndex);
            LocalDateTime anchor = busSchedule.getDirection() == Direction.TO_SCHOOL
                    ? busSchedule.getArrivalTime()
                    : busSchedule.getDepartureTime();
            long shiftMinutes = busSchedule.getDirection() == Direction.TO_SCHOOL
                    ? (profile.busStopsPerSchedule() - stopIndex) * 4L
                    : stopIndex * 4L;
            busStop.setExpectedArrivalTime(
                    busSchedule.getDirection() == Direction.TO_SCHOOL
                            ? anchor.minusMinutes(shiftMinutes)
                            : anchor.plusMinutes(shiftMinutes)
            );
            stops.add(busStop);
        }
        path.setBusStop(stops);
        return path;
    }

    private List<User> createUsers(
            StressScenarioProfile profile,
            List<School> schools,
            int count,
            String group,
            Faker faker,
            Random random
    ) {
        List<User> users = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            School school = schools.get(index % schools.size());
            Home home = new Home(
                    null,
                    school.getLatitude() + randomOffset(random, 0.03d),
                    school.getLongitude() + randomOffset(random, 0.03d),
                    school.getLatitude() + randomOffset(random, 0.01d),
                    school.getLongitude() + randomOffset(random, 0.01d),
                    "stress_stop_" + group + "_" + index,
                    profile.namespace() + "_" + faker.address().streetAddress()
            );
            Timetable timetable = new Timetable(
                    null,
                    LocalTime.of(9, 0), LocalTime.of(17, 0),
                    LocalTime.of(9, 0), LocalTime.of(17, 0),
                    LocalTime.of(9, 0), LocalTime.of(17, 0),
                    LocalTime.of(9, 0), LocalTime.of(17, 0),
                    LocalTime.of(9, 0), LocalTime.of(17, 0)
            );
            users.add(User.builder()
                    .name(faker.name().fullName())
                    .email(String.format("%s_%s_%04d@dingdong.local", profile.namespace(), group, index + 1))
                    .password(passwordEncoder.encode(DEFAULT_PASSWORD))
                    .role(Role.USER)
                    .school(school)
                    .home(home)
                    .timetable(timetable)
                    .createdAt(LocalDateTime.now())
                    .build());
        }
        return users;
    }

    private List<Wallet> createWallets(List<User> users) {
        List<Wallet> wallets = new ArrayList<>();
        for (User user : users) {
            Wallet wallet = new Wallet();
            wallet.setUserId(user.getId());
            wallet.welcomeMoneyCharge(WELCOME_BALANCE);
            wallets.add(wallet);
        }
        return wallets;
    }

    private List<Reservation> createPreReservedReservations(
            StressScenarioProfile profile,
            List<BusSchedule> schedules,
            List<User> preUsers
    ) {
        List<Reservation> reservations = new ArrayList<>();
        Iterator<User> iterator = preUsers.iterator();
        for (BusSchedule schedule : schedules) {
            int preReservedSeats = profile.busCapacity() - schedule.getRemainingSeats();
            List<BusStop> stops = sortedStops(schedule);
            for (int index = 0; index < preReservedSeats && iterator.hasNext(); index++) {
                User user = iterator.next();
                Reservation reservation = Reservation.builder()
                        .userId(user.getId())
                        .direction(schedule.getDirection())
                        .type(ReservationType.TOGETHER)
                        .status(ReservationStatus.ALLOCATED)
                        .startDate(schedule.getStartDate())
                        .departureTime(schedule.getDepartureTime())
                        .arrivalTime(schedule.getArrivalTime())
                        .build();
                BusStop stop = stops.get(index % stops.size());
                Ticket ticket = new Ticket(null, schedule.getId(), stop.getId(), reservation);
                reservation.issueTicket(ticket);
                reservations.add(reservation);
            }
        }
        return reservations;
    }

    private StressManifest buildManifest(StressScenarioProfile profile, List<User> loadUsers, List<BusSchedule> schedules) {
        Map<Long, List<BusSchedule>> schedulesBySchool = schedules.stream()
                .sorted(Comparator.comparing(BusSchedule::getId))
                .collect(Collectors.groupingBy(BusSchedule::getSchoolId, LinkedHashMap::new, Collectors.toList()));

        List<StressManifest.ScheduleTarget> scheduleTargets = schedules.stream()
                .sorted(Comparator.comparing(BusSchedule::getId))
                .map(schedule -> new StressManifest.ScheduleTarget(
                        schedule.getSchoolId(),
                        schedule.getId(),
                        sortedStops(schedule).stream().map(BusStop::getId).toList(),
                        sortedStops(schedule).stream().limit(profile.hotBusStopsPerSchedule()).map(BusStop::getId).toList(),
                        profile.busCapacity(),
                        profile.busCapacity() - schedule.getRemainingSeats(),
                        schedule.getBus().getName().contains("_hot_")
                ))
                .toList();

        Map<Long, List<User>> usersBySchool = loadUsers.stream()
                .sorted(Comparator.comparing(User::getEmail))
                .collect(Collectors.groupingBy(user -> user.getSchool().getId(), LinkedHashMap::new, Collectors.toList()));

        List<StressManifest.LoadUser> manifestUsers = new ArrayList<>();
        for (Map.Entry<Long, List<User>> entry : usersBySchool.entrySet()) {
            List<BusSchedule> schoolSchedules = schedulesBySchool.get(entry.getKey());
            if (schoolSchedules == null || schoolSchedules.isEmpty()) {
                continue;
            }
            List<BusSchedule> hotSchedules = schoolSchedules.stream()
                    .filter(schedule -> schedule.getBus().getName().contains("_hot_"))
                    .toList();
            List<BusSchedule> coldSchedules = schoolSchedules.stream()
                    .filter(schedule -> !schedule.getBus().getName().contains("_hot_"))
                    .toList();
            int hotAssignments = Math.min(entry.getValue().size(), (int) Math.round(entry.getValue().size() * stressProperties.getTarget().getHotScheduleRatio()));

            for (int index = 0; index < entry.getValue().size(); index++) {
                User user = entry.getValue().get(index);
                BusSchedule targetSchedule;
                List<Long> candidateStops;
                if (index < hotAssignments && !hotSchedules.isEmpty()) {
                    targetSchedule = hotSchedules.get(index % hotSchedules.size());
                    candidateStops = sortedStops(targetSchedule).stream()
                            .limit(profile.hotBusStopsPerSchedule())
                            .map(BusStop::getId)
                            .toList();
                } else if (!coldSchedules.isEmpty()) {
                    targetSchedule = coldSchedules.get((index - hotAssignments + coldSchedules.size()) % coldSchedules.size());
                    candidateStops = sortedStops(targetSchedule).stream().map(BusStop::getId).toList();
                } else {
                    targetSchedule = hotSchedules.get(index % hotSchedules.size());
                    candidateStops = sortedStops(targetSchedule).stream().map(BusStop::getId).toList();
                }
                Long targetStopId = candidateStops.get(index % candidateStops.size());
                manifestUsers.add(new StressManifest.LoadUser(
                        user.getEmail(),
                        user.getSchool().getId(),
                        targetSchedule.getId(),
                        targetStopId,
                        profile.busCapacity()
                ));
            }
        }

        return new StressManifest(
                profile.key(),
                stressProperties.getSeed().getRandomSeed(),
                stressProperties.getTarget().getHotScheduleRatio(),
                DEFAULT_PASSWORD,
                LocalDateTime.now(),
                scheduleTargets,
                manifestUsers
        );
    }

    private List<BusStop> sortedStops(BusSchedule schedule) {
        if (schedule.getPath() == null || schedule.getPath().getBusStop() == null) {
            return List.of();
        }
        return schedule.getPath().getBusStop().stream()
                .sorted(Comparator.comparing(BusStop::getSequence))
                .toList();
    }

    private void writeManifest(StressScenarioProfile profile, StressManifest manifest) {
        java.nio.file.Path outputDir = java.nio.file.Path.of(stressProperties.getReport().getOutputDir());
        java.nio.file.Path manifestPath = outputDir.resolve("manifest-" + profile.key() + ".json");
        try {
            Files.createDirectories(outputDir);
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);
            log.info("Stress manifest written to {}", manifestPath.toAbsolutePath());
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to write stress manifest", exception);
        }
    }

    private double randomOffset(Random random, double scale) {
        return (random.nextDouble() - 0.5d) * scale;
    }

    private record ScenarioData(List<User> loadUsers, List<BusSchedule> schedules) {
    }
}
