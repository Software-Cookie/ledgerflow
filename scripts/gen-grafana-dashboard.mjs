// Generates deploy/grafana/dashboards/ledgerflow.json from a compact panel list.
// Run: node scripts/gen-grafana-dashboard.mjs
import fs from 'node:fs';

const BLUE = '#1F4FD8', INK = '#0F1218', GREY = '#8A93A3';
const ds = { type: 'prometheus', uid: 'prometheus' };
let id = 1;
const panel = (title, type, targets, grid, extra = {}) => ({
  id: id++, title, type, datasource: ds, gridPos: grid,
  targets: targets.map(([expr, legend], i) => ({ refId: String.fromCharCode(65 + i), expr, legendFormat: legend, datasource: ds })),
  fieldConfig: { defaults: { color: { mode: 'fixed', fixedColor: BLUE }, ...(extra.defaults || {}) }, overrides: extra.overrides || [] },
  options: extra.options || {},
});
const stat = (title, expr, x, y, unit = 'short', thresholds) => panel(title, 'stat', [[expr, title]], { x, y, w: 4, h: 4 }, {
  defaults: { unit, thresholds: thresholds || { mode: 'absolute', steps: [{ color: BLUE, value: null }] }, color: { mode: 'thresholds' } },
  options: { colorMode: 'background', graphMode: 'none', reduceOptions: { calcs: ['lastNotNull'] } },
});
const ts = (title, targets, x, y, unit = 'short', w = 12) => panel(title, 'timeseries', targets, { x, y, w, h: 8 }, {
  defaults: { unit, custom: { lineWidth: 2, fillOpacity: 8 }, color: { mode: 'palette-classic' } },
});
const bad = { mode: 'absolute', steps: [{ color: BLUE, value: null }, { color: INK, value: 1 }] };

const panels = [
  stat('Orders / min', 'sum(rate(ledgerflow_orders_created_total[5m])) * 60', 0, 0),
  stat('p95 saga (s)', 'histogram_quantile(0.95, sum by (le) (rate(ledgerflow_saga_duration_seconds_bucket{outcome="completed"}[5m])))', 4, 0, 's'),
  stat('Compensations / min', 'sum(rate(ledgerflow_saga_compensations_total[5m])) * 60', 8, 0),
  stat('Reconciliation discrepancies', 'max(ledgerflow_reconciliation_discrepancies) or vector(0)', 12, 0, 'short', bad),
  stat('Dead letters (open)', 'sum(ledgerflow_dlq_size) or vector(0)', 16, 0, 'short', bad),
  stat('Sagas needing review', 'sum(ledgerflow_saga_instances{state="FAILED"}) or vector(0)', 20, 0, 'short', bad),

  ts('Saga outcomes per minute', [
    ['sum by (outcome) (rate(ledgerflow_saga_duration_seconds_count[2m])) * 60', '{{outcome}}'],
  ], 0, 4),
  ts('Saga duration percentiles (completed)', [
    ['histogram_quantile(0.50, sum by (le) (rate(ledgerflow_saga_duration_seconds_bucket{outcome="completed"}[5m])))', 'p50'],
    ['histogram_quantile(0.95, sum by (le) (rate(ledgerflow_saga_duration_seconds_bucket{outcome="completed"}[5m])))', 'p95'],
    ['histogram_quantile(0.99, sum by (le) (rate(ledgerflow_saga_duration_seconds_bucket{outcome="completed"}[5m])))', 'p99'],
  ], 12, 4, 's'),
  ts('Outbox lag (age of oldest unsent event)', [['max by (application) (ledgerflow_outbox_lag_seconds)', '{{application}}']], 0, 12, 's'),
  ts('Outbox pending events', [['sum by (application) (ledgerflow_outbox_pending)', '{{application}}']], 12, 12),
  ts('Consumer lag (records behind)', [['max by (application) (kafka_consumer_fetch_manager_records_lag_max)', '{{application}}']], 0, 20),
  ts('Retries and dead letters per minute', [
    ['sum by (consumer, level) (rate(ledgerflow_consumer_retried_total[5m])) * 60', 'retry L{{level}} {{consumer}}'],
    ['sum by (consumer) (rate(ledgerflow_consumer_dead_lettered_total[5m])) * 60', 'DLQ {{consumer}}'],
    ['sum by (consumer) (rate(ledgerflow_consumer_duplicates_total[5m])) * 60', 'duplicates skipped {{consumer}}'],
  ], 12, 20),
  ts('Handler latency p95 by event', [
    ['histogram_quantile(0.95, sum by (le, event_type) (rate(ledgerflow_consumer_handle_seconds_bucket[5m])))', '{{event_type}}'],
  ], 0, 28, 's'),
  ts('Payment provider and webhooks', [
    ['sum by (status) (rate(ledgerflow_payment_charges_total[5m])) * 60', 'charges {{status}}'],
    ['sum by (outcome) (rate(ledgerflow_payment_webhooks_total[5m])) * 60', 'webhooks {{outcome}}'],
  ], 12, 28),
  ts('HTTP p95 by service', [
    ['histogram_quantile(0.95, sum by (le, application) (rate(http_server_requests_seconds_bucket{uri!~"/actuator.*"}[5m])))', '{{application}}'],
  ], 0, 36, 's'),
  ts('Optimistic-lock conflicts re-run (inventory)', [
    ['sum by (consumer) (rate(ledgerflow_consumer_conflicts_total[5m])) * 60', '{{consumer}}'],
  ], 12, 36),
];

const dashboard = {
  uid: 'ledgerflow-overview', title: 'LedgerFlow overview', tags: ['ledgerflow'], timezone: 'browser',
  schemaVersion: 39, version: 1, refresh: '10s', time: { from: 'now-30m', to: 'now' }, panels,
  annotations: { list: [] }, templating: { list: [] },
};
fs.writeFileSync(new URL('../deploy/grafana/dashboards/ledgerflow.json', import.meta.url), JSON.stringify(dashboard, null, 2) + '\n');
console.log(`wrote ${panels.length} panels`);
