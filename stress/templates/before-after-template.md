# Reservation Stress Comparison

| version | success rate | failure rate | p50 | p95 | p99 | NO_SEATS | EXCEEDED_RESERVATION_DEADLINE | EXPIRED_RESERVATION_DATE | ALREADY_HAS_SAME_RESERVATION / ALREADY_USED | 5xx | overbooked | duplicate confirm success | seat leak |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| before |  |  |  |  |  |  |  |  |  |  |  |  |  |
| after |  |  |  |  |  |  |  |  |  |  |  |  |  |

Request/confirm phase latencies are recorded separately in Grafana and in the k6 markdown summary.
