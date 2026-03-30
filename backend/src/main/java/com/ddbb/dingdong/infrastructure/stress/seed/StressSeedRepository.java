package com.ddbb.dingdong.infrastructure.stress.seed;

import com.ddbb.dingdong.domain.reservation.entity.Reservation;
import com.ddbb.dingdong.domain.transportation.entity.Bus;
import com.ddbb.dingdong.domain.transportation.entity.BusSchedule;
import com.ddbb.dingdong.domain.user.entity.School;
import com.ddbb.dingdong.domain.user.entity.User;
import com.ddbb.dingdong.domain.user.repository.SchoolRepository;
import com.ddbb.dingdong.domain.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class StressSeedRepository {
    private final EntityManager entityManager;
    private final UserRepository userRepository;
    private final SchoolRepository schoolRepository;

    public boolean hasScenarioData(String namespace) {
        Long count = entityManager.createQuery(
                        "select count(u.id) from User u where u.email like :pattern",
                        Long.class
                )
                .setParameter("pattern", namespace + "_load_%")
                .getSingleResult();
        return count != null && count > 0;
    }

    public List<User> loadUsers(String namespace) {
        return entityManager.createQuery(
                        "select u from User u join fetch u.school where u.email like :pattern order by u.email",
                        User.class
                )
                .setParameter("pattern", namespace + "_load_%")
                .getResultList();
    }

    public List<BusSchedule> loadSchedules(String namespace) {
        List<BusSchedule> schedules = entityManager.createQuery(
                        """
                        select distinct bs
                        from BusSchedule bs
                        join fetch bs.bus b
                        left join fetch bs.path p
                        left join fetch p.busStop stops
                        where b.name like :pattern
                        order by bs.id
                        """,
                        BusSchedule.class
                )
                .setParameter("pattern", namespace + "_%")
                .getResultList();
        schedules.forEach(schedule -> {
            if (schedule.getPath() != null && schedule.getPath().getBusStop() != null) {
                schedule.getPath().getBusStop().sort((left, right) -> Integer.compare(left.getSequence(), right.getSequence()));
            }
        });
        return schedules;
    }

    public void deleteScenarioData(String namespace, LocalDate fromDate) {
        List<Long> scheduleIds = entityManager.createQuery(
                        "select bs.id from BusSchedule bs where bs.bus.name like :pattern",
                        Long.class
                )
                .setParameter("pattern", namespace + "_%")
                .getResultList();
        List<Long> userIds = entityManager.createQuery(
                        "select u.id from User u where u.email like :pattern",
                        Long.class
                )
                .setParameter("pattern", namespace + "_%")
                .getResultList();
        List<Long> schoolIds = entityManager.createQuery(
                        "select s.id from School s where s.name like :pattern",
                        Long.class
                )
                .setParameter("pattern", namespace + "_%")
                .getResultList();

        List<Long> reservationIds = userIds.isEmpty()
                ? Collections.emptyList()
                : entityManager.createQuery(
                                "select r.id from Reservation r where r.userId in :userIds and r.startDate >= :fromDate",
                                Long.class
                        )
                        .setParameter("userIds", userIds)
                        .setParameter("fromDate", fromDate)
                        .getResultList();

        if (!scheduleIds.isEmpty()) {
            entityManager.createQuery("delete from Point p where p.line.id in (select l.id from Line l where l.path.busSchedule.id in :scheduleIds)")
                    .setParameter("scheduleIds", scheduleIds)
                    .executeUpdate();
            entityManager.createQuery("delete from Line l where l.path.busSchedule.id in :scheduleIds")
                    .setParameter("scheduleIds", scheduleIds)
                    .executeUpdate();
            entityManager.createQuery("delete from BusStop bs where bs.path.busSchedule.id in :scheduleIds")
                    .setParameter("scheduleIds", scheduleIds)
                    .executeUpdate();
            entityManager.createQuery("delete from Path p where p.busSchedule.id in :scheduleIds")
                    .setParameter("scheduleIds", scheduleIds)
                    .executeUpdate();
        }

        if (!reservationIds.isEmpty()) {
            entityManager.createQuery("delete from Location l where l.reservationId in :reservationIds")
                    .setParameter("reservationIds", reservationIds)
                    .executeUpdate();
            entityManager.createQuery("delete from Ticket t where t.reservation.id in :reservationIds")
                    .setParameter("reservationIds", reservationIds)
                    .executeUpdate();
            entityManager.createQuery("delete from Reservation r where r.id in :reservationIds")
                    .setParameter("reservationIds", reservationIds)
                    .executeUpdate();
        }

        if (!userIds.isEmpty()) {
            entityManager.createQuery("delete from DingdongMoneyUsageHistory h where h.wallet.userId in :userIds")
                    .setParameter("userIds", userIds)
                    .executeUpdate();
            entityManager.createQuery("delete from Wallet w where w.userId in :userIds")
                    .setParameter("userIds", userIds)
                    .executeUpdate();
            List<User> users = entityManager.createQuery(
                            "select u from User u where u.id in :userIds",
                            User.class
                    )
                    .setParameter("userIds", userIds)
                    .getResultList();
            userRepository.deleteAll(users);
        }

        if (!scheduleIds.isEmpty()) {
            entityManager.createQuery("delete from BusSchedule bs where bs.id in :scheduleIds")
                    .setParameter("scheduleIds", scheduleIds)
                    .executeUpdate();
            entityManager.createQuery("delete from Bus b where b.name like :pattern")
                    .setParameter("pattern", namespace + "_%")
                    .executeUpdate();
        }

        if (!schoolIds.isEmpty()) {
            List<School> schools = entityManager.createQuery(
                            "select s from School s where s.id in :schoolIds",
                            School.class
                    )
                    .setParameter("schoolIds", schoolIds)
                    .getResultList();
            schoolRepository.deleteAll(schools);
        }

        entityManager.flush();
        entityManager.clear();
    }

    public List<Long> findScenarioScheduleIds(String namespace) {
        return entityManager.createQuery(
                        "select bs.id from BusSchedule bs where bs.bus.name like :pattern",
                        Long.class
                )
                .setParameter("pattern", namespace + "_%")
                .getResultList();
    }

    public List<Bus> findScenarioBuses(String namespace) {
        return entityManager.createQuery(
                        "select b from Bus b where b.name like :pattern",
                        Bus.class
                )
                .setParameter("pattern", namespace + "_%")
                .getResultList();
    }

    public List<Reservation> saveReservations(List<Reservation> reservations) {
        reservations.forEach(entityManager::persist);
        entityManager.flush();
        return reservations;
    }
}
