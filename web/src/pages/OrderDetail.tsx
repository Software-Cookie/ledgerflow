import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { api, ApiError, isAdmin, type JournalEntry, type Order, type Session } from '../api';
import { clock, formatMoney, shortId } from '../money';
import { StatusChip } from '../components/StatusChip';
import { SagaTrack } from '../components/SagaTrack';

const FINAL = ['CONFIRMED', 'CANCELLED', 'REFUNDED'];
const ACTION_TEXT: Record<string, string> = {
  STARTED: 'Saga started',
  COMMAND_SENT: 'Command sent',
  SUCCEEDED: 'Step succeeded',
  FAILED: 'Step failed',
  RETRY: 'No reply, sent again',
  TIMED_OUT: 'Gave up waiting',
  COMPENSATE_SENT: 'Undo sent',
  COMPENSATED: 'Undo confirmed',
  COMPLETED: 'Saga completed',
  SAGA_COMPENSATED: 'Everything undone',
  SAGA_FAILED: 'Needs manual review',
  IGNORED: 'Stale message ignored',
};

export function OrderDetail({ session }: { session: Session }) {
  const { id } = useParams();
  const [order, setOrder] = useState<Order | null>(null);
  const [entries, setEntries] = useState<JournalEntry[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [refunding, setRefunding] = useState(false);
  const admin = isAdmin(session);

  useEffect(() => {
    let alive = true;
    let timer: ReturnType<typeof setTimeout>;
    const load = async () => {
      try {
        const o = await api<Order>(`/orders/${id}`);
        if (!alive) return;
        setOrder(o);
        setError(null);
        if (admin) api<JournalEntry[]>(`/ledger/entries?orderId=${id}`).then((e) => alive && setEntries(e)).catch(() => {});
        const busy = !FINAL.includes(o.status) || o.sagas.some((s) => s.state === 'RUNNING' || s.state === 'COMPENSATING');
        timer = setTimeout(load, busy ? 700 : 5000);
      } catch (e) {
        if (alive) setError(e instanceof ApiError && e.status === 404 ? 'This order does not exist or belongs to someone else.' : (e as Error).message);
      }
    };
    load();
    return () => {
      alive = false;
      clearTimeout(timer);
    };
  }, [id, admin]);

  const refund = async () => {
    setRefunding(true);
    try {
      await api(`/orders/${id}/refund`, { method: 'POST' });
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setRefunding(false);
    }
  };

  if (error && !order) return <div className="error" role="alert">{error}</div>;
  if (!order) return <p className="muted">Loading order…</p>;

  const canRefund = order.status === 'CONFIRMED' && !order.sagas.some((s) => s.type === 'ORDER_REFUND');
  const elapsed = (s: Order['sagas'][number]) =>
    s.completedAt ? `${((new Date(s.completedAt).getTime() - new Date(s.createdAt).getTime()) / 1000).toFixed(2)} s` : 'in progress';

  return (
    <div className="stack">
      <div className="page-head">
        <div className="order-hero">
          <Link to="/orders" className="small">Back to orders</Link>
          <h1>Order {shortId(order.id)}</h1>
          <div className="row">
            <StatusChip status={order.status} />
            <span className="muted small">{order.merchantId} · version {order.version}</span>
          </div>
        </div>
        <div className="right">
          <div className="amount-big">{formatMoney(order.amountMinor, order.currency)}</div>
          {canRefund && (
            <button className="ghost" style={{ marginTop: 12 }} disabled={refunding} onClick={refund}>
              {refunding ? 'Requesting refund…' : 'Refund this order'}
            </button>
          )}
        </div>
      </div>

      {order.statusReason && order.status !== 'CONFIRMED' && (
        <div className={order.status === 'CANCELLED' ? 'notice dark' : 'notice'}>
          <strong>{order.status === 'CANCELLED' ? 'Why it was cancelled: ' : 'Note: '}</strong>{order.statusReason}
        </div>
      )}
      {error && <div className="error" role="alert">{error}</div>}

      {order.sagas.map((saga) => (
        <section key={saga.id} className="section stack" style={{ gap: 14 }}>
          <div className="row" style={{ justifyContent: 'space-between' }}>
            <h2 style={{ margin: 0 }}>{saga.type === 'ORDER_REFUND' ? 'Refund' : 'Fulfilment'}</h2>
            <span className="row small muted"><StatusChip status={saga.state} /> {elapsed(saga)}</span>
          </div>
          <SagaTrack saga={saga} />
          <details open={saga.state !== 'COMPLETED'}>
            <summary className="small" style={{ cursor: 'pointer', fontWeight: 600 }}>Step log ({saga.timeline.length} events)</summary>
            <ol className="timeline">
              {saga.timeline.map((t, i) => (
                <li key={i}>
                  <time>{clock(t.at)}</time>
                  <span className={`act ${t.action.startsWith('COMPENSAT') || t.action === 'SAGA_COMPENSATED' ? 'comp' : t.action === 'SUCCEEDED' || t.action === 'COMPLETED' ? 'fwd' : ''}`}>
                    {ACTION_TEXT[t.action] ?? t.action}
                  </span>
                  <span className="muted">{t.step.replaceAll('_', ' ').toLowerCase()} · {t.detail}</span>
                </li>
              ))}
            </ol>
          </details>
        </section>
      ))}

      <section className="section">
        <h2>Items</h2>
        <table>
          <thead><tr><th>SKU</th><th className="num">Qty</th><th className="num">Unit price</th><th className="num">Line total</th></tr></thead>
          <tbody>
            {order.items.map((i) => (
              <tr key={i.sku}>
                <td>{i.sku}</td>
                <td className="num">{i.quantity}</td>
                <td className="num">{formatMoney(i.unitPriceMinor, order.currency)}</td>
                <td className="num">{formatMoney(i.unitPriceMinor * i.quantity, order.currency)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      {admin && (
        <section className="section stack" style={{ gap: 12 }}>
          <h2>Ledger entries for this order</h2>
          {entries.length === 0 && <p className="muted small">Nothing posted. Orders that stop before the ledger step leave the books untouched.</p>}
          {entries.map((e) => <EntryCard key={e.id} entry={e} />)}
        </section>
      )}
    </div>
  );
}

export function EntryCard({ entry }: { entry: JournalEntry }) {
  const debits = entry.lines.filter((l) => l.direction === 'DEBIT').reduce((s, l) => s + l.amountMinor, 0);
  const credits = entry.lines.filter((l) => l.direction === 'CREDIT').reduce((s, l) => s + l.amountMinor, 0);
  return (
    <article className="entry">
      <header>
        <strong>{entry.kind === 'CAPTURE' ? 'Capture' : entry.kind === 'REFUND' ? 'Refund' : 'Reversal'}</strong>
        <span className="small muted">{entry.externalRef} · {clock(entry.createdAt)}</span>
      </header>
      <table>
        <thead><tr><th>Account</th><th className="num">Debit</th><th className="num">Credit</th></tr></thead>
        <tbody>
          {entry.lines.map((l, i) => (
            <tr key={i}>
              <td>{l.account}</td>
              <td className="num dr">{l.direction === 'DEBIT' ? formatMoney(l.amountMinor, l.currency) : ''}</td>
              <td className="num cr">{l.direction === 'CREDIT' ? formatMoney(l.amountMinor, l.currency) : ''}</td>
            </tr>
          ))}
          <tr>
            <td><strong>{debits === credits ? 'Balanced' : 'NOT BALANCED'}</strong></td>
            <td className="num"><strong>{formatMoney(debits, entry.currency)}</strong></td>
            <td className="num"><strong>{formatMoney(credits, entry.currency)}</strong></td>
          </tr>
        </tbody>
      </table>
    </article>
  );
}
