# Dingdong Reservation Stress Stack

## What it provisions
- `MySQL` on `localhost:3307`
- `backend` with `SPRING_PROFILES_ACTIVE=stress` on `localhost:8080`
- `Prometheus` on `localhost:9090`
- `Grafana` on `localhost:3000` with a pre-provisioned `Dingdong Reservation Stress` dashboard
- `k6` as an on-demand load runner

## Start peak profile
```bash
cd /Users/jwsong/IdeaProjects/team1-dingdong
STRESS_SEED_PROFILE=peak \
STRESS_PROFILE=peak \
STRESS_TARGET_HOT_SCHEDULE_RATIO=0.65 \
docker compose -f stress/docker-compose.yml up --build -d mysql backend prometheus grafana
docker compose -f stress/docker-compose.yml --profile load run --rm k6
```

## Start saturation profile
```bash
cd /Users/jwsong/IdeaProjects/team1-dingdong
STRESS_SEED_PROFILE=saturation \
STRESS_PROFILE=saturation \
STRESS_TARGET_HOT_SCHEDULE_RATIO=0.85 \
docker compose -f stress/docker-compose.yml up --build -d --force-recreate mysql backend prometheus grafana
docker compose -f stress/docker-compose.yml --profile load run --rm k6
```

## Outputs
- manifest: `stress/reports/manifest-<profile>.json`
- k6 json summary: `stress/reports/summary-<profile>.json`
- k6 markdown summary: `stress/reports/summary-<profile>.md`
- comparison template: `stress/templates/before-after-template.md`

## Dashboard and metrics
- Grafana: `http://localhost:3000` (`admin` / `admin`)
- Prometheus: `http://localhost:9090`
- Actuator Prometheus: `http://localhost:8080/actuator/prometheus`
- Invariant counters:
  - `dingdong.reservation.invariant.overbooked`
  - `dingdong.reservation.invariant.duplicate_confirm_success`
  - `dingdong.reservation.invariant.seat_leak`

## Notes
- `STRESS_SEED_RESET=true` recreates only the `stress_` namespace and the profile's future date range.
- `STRESS_SEED_RESET=false` reuses already seeded data and rewrites only the manifest.
- TTL expiry users intentionally wait `TTL_DELAY_SECONDS` seconds. The default is `310`, which exceeds the current five-minute token TTL.
