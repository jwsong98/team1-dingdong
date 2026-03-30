import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';
import { sleep } from 'k6';

const profile = __ENV.STRESS_PROFILE || 'peak';
const manifestPath = __ENV.MANIFEST_FILE || '/scripts/sample-manifest.json';
const manifest = JSON.parse(open(manifestPath));
const baseUrl = __ENV.BASE_URL || 'http://backend:8080';
const reportDir = __ENV.REPORT_DIR || '/reports';
const ttlDelaySeconds = Number(__ENV.TTL_DELAY_SECONDS || '310');

const profileConfig = {
  peak: {
    duplicateRate: 0.05,
    ttlRate: 0.02,
    vus: { normal: 180, duplicate: 60, ttl: 24 },
    maxDuration: { normal: '8m', duplicate: '8m', ttl: '12m' },
    requestThreshold: 'p(95)<150',
    confirmThreshold: 'p(95)<300',
    serverErrorThreshold: 'rate<0.001',
  },
  saturation: {
    duplicateRate: 0.15,
    ttlRate: 0.10,
    vus: { normal: 650, duplicate: 200, ttl: 120 },
    maxDuration: { normal: '15m', duplicate: '15m', ttl: '20m' },
    requestThreshold: 'p(99)<500',
    confirmThreshold: 'p(99)<1000',
    serverErrorThreshold: 'rate<0.01',
  },
};

const config = profileConfig[profile] || profileConfig.peak;
const split = splitUsers(manifest.users, config);

export const options = {
  scenarios: buildScenarios(split, config),
  thresholds: {
    reservation_request_latency: [config.requestThreshold],
    reservation_confirm_latency: [config.confirmThreshold],
    server_error_rate: [config.serverErrorThreshold],
  },
};

const requestLatency = new Trend('reservation_request_latency');
const confirmLatency = new Trend('reservation_confirm_latency');
const endToEndLatency = new Trend('reservation_end_to_end_latency');
const serverErrorRate = new Rate('server_error_rate');

const requestSuccess = new Counter('request_success_total');
const requestNoSeats = new Counter('request_no_seats_total');
const requestDeadline = new Counter('request_exceeded_deadline_total');
const requestExpired = new Counter('request_expired_total');
const requestDuplicate = new Counter('request_duplicate_total');
const requestServerError = new Counter('request_server_error_total');

const confirmSuccess = new Counter('confirm_success_total');
const confirmNoSeats = new Counter('confirm_no_seats_total');
const confirmDeadline = new Counter('confirm_exceeded_deadline_total');
const confirmExpired = new Counter('confirm_expired_total');
const confirmDuplicate = new Counter('confirm_duplicate_total');
const confirmServerError = new Counter('confirm_server_error_total');
const duplicateConfirmUnexpectedSuccess = new Counter('duplicate_confirm_unexpected_success_total');

export function normalFlow() {
  executeFlow(split.normal, 'normal');
}

export function duplicateFlow() {
  executeFlow(split.duplicate, 'duplicate');
}

export function ttlFlow() {
  executeFlow(split.ttl, 'ttl');
}

function executeFlow(users, mode) {
  if (!users.length) {
    return;
  }
  const user = users[exec.scenario.iterationInTest % users.length];
  const loginResponse = http.post(
    `${baseUrl}/api/auth/login`,
    JSON.stringify({ email: user.email, password: manifest.defaultPassword }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  serverErrorRate.add(loginResponse.status >= 500);
  if (loginResponse.status !== 200) {
    return;
  }

  const startedAt = Date.now();
  const requestStartedAt = Date.now();
  const requestResponse = http.post(
    `${baseUrl}/api/users/reservations/token/together`,
    JSON.stringify({ busStopId: user.busStopId, busScheduleId: user.busScheduleId }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  requestLatency.add(Date.now() - requestStartedAt);
  recordOutcome('request', requestResponse);

  if (requestResponse.status !== 200) {
    endToEndLatency.add(Date.now() - startedAt);
    return;
  }

  const token = JSON.parse(requestResponse.body).token;
  if (mode === 'ttl') {
    sleep(ttlDelaySeconds);
  }

  const confirmStartedAt = Date.now();
  const confirmResponse = http.post(
    `${baseUrl}/api/users/reservations/together`,
    JSON.stringify({ token, busStopId: user.busStopId, busScheduleId: user.busScheduleId }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  confirmLatency.add(Date.now() - confirmStartedAt);
  recordOutcome('confirm', confirmResponse);

  if (mode === 'duplicate' && confirmResponse.status === 200) {
    const duplicateResponse = http.post(
      `${baseUrl}/api/users/reservations/together`,
      JSON.stringify({ token, busStopId: user.busStopId, busScheduleId: user.busScheduleId }),
      { headers: { 'Content-Type': 'application/json' } }
    );
    if (duplicateResponse.status === 200) {
      duplicateConfirmUnexpectedSuccess.add(1);
    } else {
      recordOutcome('confirm', duplicateResponse);
    }
  }

  endToEndLatency.add(Date.now() - startedAt);
}

function recordOutcome(phase, response) {
  serverErrorRate.add(response.status >= 500);
  const code = resolveErrorCode(response);
  if (phase === 'request') {
    if (response.status === 200) {
      requestSuccess.add(1);
      return;
    }
    if (code === 'NO_SEATS') requestNoSeats.add(1);
    else if (code === 'EXCEEDED_RESERVATION_DEADLINE') requestDeadline.add(1);
    else if (code === 'EXPIRED_RESERVATION_DATE') requestExpired.add(1);
    else if (code === 'ALREADY_HAS_SAME_RESERVATION') requestDuplicate.add(1);
    if (response.status >= 500) requestServerError.add(1);
    return;
  }

  if (response.status === 200) {
    confirmSuccess.add(1);
    return;
  }
  if (code === 'NO_SEATS') confirmNoSeats.add(1);
  else if (code === 'EXCEEDED_RESERVATION_DEADLINE') confirmDeadline.add(1);
  else if (code === 'EXPIRED_RESERVATION_DATE' || code === 'EXPIRED') confirmExpired.add(1);
  else if (code === 'ALREADY_HAS_SAME_RESERVATION' || code === 'ALREADY_USED') confirmDuplicate.add(1);
  if (response.status >= 500) confirmServerError.add(1);
}

function resolveErrorCode(response) {
  if (!response.body) {
    return response.status >= 500 ? 'HTTP_5XX' : 'UNKNOWN';
  }
  try {
    return JSON.parse(response.body).code || (response.status >= 500 ? 'HTTP_5XX' : 'UNKNOWN');
  } catch (_error) {
    return response.status >= 500 ? 'HTTP_5XX' : 'UNKNOWN';
  }
}

function splitUsers(users, currentConfig) {
  const duplicateCount = Math.max(1, Math.round(users.length * currentConfig.duplicateRate));
  const ttlCount = Math.max(1, Math.round(users.length * currentConfig.ttlRate));
  const normalCount = Math.max(1, users.length - duplicateCount - ttlCount);
  return {
    normal: users.slice(0, normalCount),
    duplicate: users.slice(normalCount, normalCount + duplicateCount),
    ttl: users.slice(normalCount + duplicateCount, normalCount + duplicateCount + ttlCount),
  };
}

function buildScenarios(groups, currentConfig) {
  const scenarios = {};
  if (groups.normal.length) {
    scenarios.normal = {
      executor: 'shared-iterations',
      exec: 'normalFlow',
      vus: currentConfig.vus.normal,
      iterations: groups.normal.length,
      maxDuration: currentConfig.maxDuration.normal,
    };
  }
  if (groups.duplicate.length) {
    scenarios.duplicate = {
      executor: 'shared-iterations',
      exec: 'duplicateFlow',
      vus: currentConfig.vus.duplicate,
      iterations: groups.duplicate.length,
      maxDuration: currentConfig.maxDuration.duplicate,
      startTime: '5s',
    };
  }
  if (groups.ttl.length) {
    scenarios.ttl = {
      executor: 'shared-iterations',
      exec: 'ttlFlow',
      vus: currentConfig.vus.ttl,
      iterations: groups.ttl.length,
      maxDuration: currentConfig.maxDuration.ttl,
      startTime: '10s',
    };
  }
  return scenarios;
}

export function handleSummary(data) {
  const successCount = metricValue(data, 'confirm_success_total');
  const failureCount = Math.max(0, manifest.users.length - successCount);
  const markdown = [
    `# Reservation Stress Summary (${profile})`,
    '',
    '| Metric | Value |',
    '| --- | ---: |',
    `| success rate | ${rate(successCount, manifest.users.length)} |`,
    `| failure rate | ${rate(failureCount, manifest.users.length)} |`,
    `| end-to-end p50 | ${formatMetric(data, 'reservation_end_to_end_latency', 'p(50)')} ms |`,
    `| end-to-end p95 | ${formatMetric(data, 'reservation_end_to_end_latency', 'p(95)')} ms |`,
    `| end-to-end p99 | ${formatMetric(data, 'reservation_end_to_end_latency', 'p(99)')} ms |`,
    `| request p95 | ${formatMetric(data, 'reservation_request_latency', 'p(95)')} ms |`,
    `| confirm p95 | ${formatMetric(data, 'reservation_confirm_latency', 'p(95)')} ms |`,
    `| NO_SEATS | ${metricValue(data, 'request_no_seats_total') + metricValue(data, 'confirm_no_seats_total')} |`,
    `| EXCEEDED_RESERVATION_DEADLINE | ${metricValue(data, 'request_exceeded_deadline_total') + metricValue(data, 'confirm_exceeded_deadline_total')} |`,
    `| EXPIRED_RESERVATION_DATE | ${metricValue(data, 'request_expired_total') + metricValue(data, 'confirm_expired_total')} |`,
    `| ALREADY_HAS_SAME_RESERVATION / ALREADY_USED | ${metricValue(data, 'request_duplicate_total') + metricValue(data, 'confirm_duplicate_total')} |`,
    `| 5xx | ${metricValue(data, 'request_server_error_total') + metricValue(data, 'confirm_server_error_total')} |`,
    `| duplicate confirm unexpected success | ${metricValue(data, 'duplicate_confirm_unexpected_success_total')} |`,
    '',
    'Invariant counters (`overbooked`, `seat_leak`, `duplicate_confirm_success`) are visible from Grafana or `/actuator/metrics` after the run.',
    '',
  ].join('\n');

  return {
    stdout: markdown,
    [`${reportDir}/summary-${profile}.json`]: JSON.stringify(data, null, 2),
    [`${reportDir}/summary-${profile}.md`]: markdown,
  };
}

function formatMetric(data, metricName, key) {
  const metric = data.metrics[metricName];
  if (!metric || !metric.values || metric.values[key] === undefined) {
    return 'n/a';
  }
  return metric.values[key].toFixed(2);
}

function metricValue(data, metricName) {
  const metric = data.metrics[metricName];
  if (!metric || !metric.values) {
    return 0;
  }
  return Math.round(metric.values.count || 0);
}

function rate(value, total) {
  if (!total) {
    return '0.00%';
  }
  return `${((value / total) * 100).toFixed(2)}%`;
}
