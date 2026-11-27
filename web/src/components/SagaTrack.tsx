import type { Saga } from '../api';

/**
 * The saga as a track: forward steps run left to right in blue; compensations run back underneath in black,
 * dashed, so "what happened and what was undone" reads at a glance.
 */
const STEPS: Record<Saga['type'], { name: string; label: string; undo: string }[]> = {
  ORDER_FULFILLMENT: [
    { name: 'RESERVE_STOCK', label: 'Reserve stock', undo: 'Stock released' },
    { name: 'CHARGE_PAYMENT', label: 'Charge card', undo: 'Payment refunded' },
    { name: 'POST_LEDGER', label: 'Post to ledger', undo: 'Entry reversed' },
  ],
  ORDER_REFUND: [
    { name: 'REFUND_PAYMENT', label: 'Refund card', undo: '' },
    { name: 'POST_REFUND_LEDGER', label: 'Book refund', undo: '' },
    { name: 'RESTOCK', label: 'Restock', undo: '' },
  ],
};

const X0 = 40;
const GAP = 210;
const Y = 46;
const YB = 128;

type StopState = 'done' | 'current' | 'failed' | 'idle';

export function SagaTrack({ saga }: { saga: Saga }) {
  const steps = STEPS[saga.type];
  const succeeded = new Set(saga.timeline.filter((t) => t.action === 'SUCCEEDED').map((t) => t.step));
  const failed = new Set(saga.timeline.filter((t) => t.action === 'FAILED' || t.action === 'TIMED_OUT').map((t) => t.step));
  const undoSent = new Set(saga.timeline.filter((t) => t.action === 'COMPENSATE_SENT').map((t) => t.step));
  const undone = new Set(saga.timeline.filter((t) => t.action === 'COMPENSATED').map((t) => t.step));
  const retries = (step: string) => saga.timeline.filter((t) => t.step === step && t.action === 'RETRY').length;

  const stateOf = (name: string): StopState => {
    if (failed.has(name)) return 'failed';
    if (succeeded.has(name)) return 'done';
    if (saga.state === 'RUNNING' && saga.step === name) return 'current';
    return 'idle';
  };

  const finalLabel = saga.type === 'ORDER_REFUND' ? 'Refunded' : 'Confirmed';
  const finished = saga.state === 'COMPLETED';
  const lastReached = steps.reduce((acc, s, i) => (stateOf(s.name) !== 'idle' ? i : acc), -1);
  const forwardEnd = finished ? steps.length : Math.max(lastReached, 0);
  const undoIdx = steps.map((s, i) => (undoSent.has(s.name) ? i : -1)).filter((i) => i >= 0);
  const backFrom = undoIdx.length ? Math.max(...undoIdx, lastReached) : -1;
  const backTo = undoIdx.length ? Math.min(...undoIdx) : -1;
  const width = X0 * 2 + GAP * steps.length;
  const height = undoIdx.length ? 176 : 96;

  return (
    <figure className="track" aria-label={`Saga ${saga.type}: ${saga.state}`}>
      <svg viewBox={`0 0 ${width} ${height}`} role="img">
        <line x1={X0} y1={Y} x2={X0 + GAP * steps.length} y2={Y} stroke="#e2e5ea" strokeWidth={3} />
        {forwardEnd > 0 && <line x1={X0} y1={Y} x2={X0 + GAP * forwardEnd} y2={Y} stroke="#1f4fd8" strokeWidth={3} />}

        {steps.map((s, i) => {
          const x = X0 + GAP * i;
          const st = stateOf(s.name);
          const r = retries(s.name);
          return (
            <g key={s.name}>
              {st === 'done' && <circle cx={x} cy={Y} r={11} fill="#1f4fd8" />}
              {st === 'current' && (
                <circle cx={x} cy={Y} r={11} fill="#fff" stroke="#1f4fd8" strokeWidth={3}>
                  <animate attributeName="r" values="10;13;10" dur="1.4s" repeatCount="indefinite" />
                </circle>
              )}
              {st === 'idle' && <circle cx={x} cy={Y} r={10} fill="#fff" stroke="#c4c9d1" strokeWidth={2} />}
              {st === 'failed' && (
                <g>
                  <circle cx={x} cy={Y} r={12} fill="#0f1218" />
                  <path d={`M${x - 5} ${Y - 5} L${x + 5} ${Y + 5} M${x + 5} ${Y - 5} L${x - 5} ${Y + 5}`} stroke="#fff" strokeWidth={2.4} />
                </g>
              )}
              {st === 'done' && <path d={`M${x - 5} ${Y} l3.5 3.5 l6.5 -7`} stroke="#fff" strokeWidth={2.4} fill="none" />}
              <text x={x} y={Y - 22} textAnchor="middle" className="stop-label">{s.label}</text>
              <text x={x} y={Y + 32} textAnchor="middle" className="stop-sub">
                {st === 'failed' ? 'failed' : st === 'current' ? (r ? `waiting, retry ${r}` : 'waiting for reply') : st === 'done' ? (r ? `done after ${r} retr${r > 1 ? 'ies' : 'y'}` : 'done') : ''}
              </text>
            </g>
          );
        })}

        {/* final stop */}
        <g>
          <rect x={X0 + GAP * steps.length - 12} y={Y - 12} width={24} height={24} rx={5}
            fill={finished ? '#1f4fd8' : '#fff'} stroke={finished ? '#1f4fd8' : '#c4c9d1'} strokeWidth={2} />
          <text x={X0 + GAP * steps.length} y={Y - 22} textAnchor="middle" className="stop-label">{finalLabel}</text>
        </g>

        {backFrom >= 0 && (
          <g>
            <defs>
              <marker id={`arrow-${saga.id}`} viewBox="0 0 10 10" refX="5" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
                <path d="M0 0 L10 5 L0 10 z" fill="#0f1218" />
              </marker>
            </defs>
            <path d={`M${X0 + GAP * backFrom} ${Y + 44} C ${X0 + GAP * backFrom} ${YB}, ${X0 + GAP * backFrom} ${YB}, ${X0 + GAP * backFrom - 30} ${YB}`}
              stroke="#0f1218" strokeWidth={2} strokeDasharray="6 5" fill="none" />
            <line x1={X0 + GAP * backFrom - 30} y1={YB} x2={X0 + GAP * backTo + 16} y2={YB} stroke="#0f1218" strokeWidth={2}
              strokeDasharray="6 5" markerEnd={`url(#arrow-${saga.id})`} />
            {undoIdx.map((i) => {
              const s = steps[i];
              const x = X0 + GAP * i;
              const ok = undone.has(s.name);
              return (
                <g key={`u-${s.name}`}>
                  <circle cx={x} cy={YB} r={7} fill={ok ? '#0f1218' : '#fff'} stroke="#0f1218" strokeWidth={2} />
                  <text x={x} y={YB + 26} textAnchor="middle" className="comp-label">{ok ? s.undo : `${s.undo.split(' ')[0]}: pending`}</text>
                </g>
              );
            })}
          </g>
        )}
      </svg>
      <figcaption className="track-legend">
        <span><i />forward step</span>
        {backFrom >= 0 && <span><i className="back" />compensation (undo)</span>}
      </figcaption>
    </figure>
  );
}
