// k6 load test: place orders at a constant arrival rate and measure time until each order is final.
//   docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6:0.54.0 run - < loadtest/orders.js
//   k6 run -e BASE_URL=https://ledgerflow.duckdns.org -e RATE=20 -e DURATION=5m loadtest/orders.js
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const RATE = Number(__ENV.RATE || 15);
const DURATION = __ENV.DURATION || '2m';

const sagaCompletion = new Trend('saga_completion_ms', true);
const confirmed = new Counter('orders_confirmed');
const cancelled = new Counter('orders_cancelled');
const accepted = new Rate('orders_accepted');

export const options = {
  scenarios: {
    orders: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 50,
      maxVUs: 400,
    },
  },
  thresholds: {
    orders_accepted: ['rate>0.99'],
    saga_completion_ms: ['p(95)<10000'],
    http_req_failed: ['rate<0.02'],
  },
};

const ITEMS = [
  ['acme', 'ACME-MUG', 1200], ['acme', 'ACME-COFFEE-1KG', 2499], ['acme', 'ACME-KETTLE', 6450],
  ['globex', 'GLOBEX-MOUSE', 4900], ['globex', 'GLOBEX-KEYBOARD', 12900],
];

export function setup() {
  const tokens = {};
  for (const user of ['alice', 'bob']) {
    const r = http.post(`${BASE}/api/auth/login`, JSON.stringify({ username: user, password: 'password' }),
      { headers: { 'Content-Type': 'application/json' } });
    tokens[user] = r.json('accessToken');
  }
  return tokens;
}

export default function (tokens) {
  const user = Math.random() < 0.5 ? 'alice' : 'bob';
  const [merchant, sku, price] = ITEMS[Math.floor(Math.random() * ITEMS.length)];
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${tokens[user]}`,
    'Idempotency-Key': `${__VU}-${__ITER}-${Date.now()}`,
  };
  const start = Date.now();
  const res = http.post(`${BASE}/api/orders`,
    JSON.stringify({ merchantId: merchant, currency: 'USD', items: [{ sku, quantity: 1, unitPriceMinor: price }] }),
    { headers, tags: { name: 'POST /api/orders' } });
  const ok = check(res, { 'order accepted': (r) => r.status === 202 || r.status === 200 });
  accepted.add(ok);
  if (!ok) return;

  const id = res.json('id');
  for (let i = 0; i < 120; i++) {
    sleep(0.25);
    const o = http.get(`${BASE}/api/orders/${id}`, { headers, tags: { name: 'GET /api/orders/{id}' } });
    const status = o.status === 200 ? o.json('status') : null;
    if (status === 'CONFIRMED' || status === 'CANCELLED') {
      sagaCompletion.add(Date.now() - start);
      (status === 'CONFIRMED' ? confirmed : cancelled).add(1);
      return;
    }
  }
}
