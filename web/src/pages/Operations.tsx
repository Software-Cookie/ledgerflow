import { useCallback, useEffect, useState } from 'react';
import { api, type Account, type DeadLetter, type ProviderSettings } from '../api';
import { formatMoney, timeAgo } from '../money';

interface Stats {
  orders: Record<string, number>;
  sagas: Record<string, number>;
}

const SERVICES = ['order', 'inventory', 'payment', 'ledger', 'notification', 'query'] as const;

const KNOBS: { key: keyof ProviderSettings; label: string; hint: string; max: number; unit: string }[] = [
  { key: 'failurePercent', label: 'Declined cards', hint: 'charge refused', max: 100, unit: '%' },
  { key: 'timeoutPercent', label: 'Lost responses', hint: 'charged, but we never hear back', max: 100, unit: '%' },
  { key: 'asyncPercent', label: 'Slow settlement', hint: 'pending, finished by webhook', max: 100, unit: '%' },
  { key: 'duplicateWebhooks', label: 'Duplicate webhooks', hint: 'extra copies of each', max: 5, unit: '' },
  { key: 'latencyMs', label: 'Provider latency', hint: 'per call', max: 2000, unit: ' ms' },
];

export function Operations() {
  const [stats, setStats] = useState<Stats | null>(null);
  const [provider, setProvider] = useState<ProviderSettings | null>(null);
  const [saved, setSaved] = useState<string | null>(null);
  const [accounts, setAccounts] = useState<Account[]>([]);
  const [service, setService] = useState<(typeof SERVICES)[number]>('payment');
  const [dlq, setDlq] = useState<{ open: number; items: DeadLetter[] } | null>(null);
  const [error, setError] = useState<string | null>(null);

  const loadStats = useCallback(() => {
    api<Stats>('/orders/stats').then(setStats).catch((e: Error) => setError(e.message));
    api<Account[]>('/ledger/accounts').then(setAccounts).catch(() => {});
  }, []);

  const loadDlq = useCallback(() => {
    api<{ open: number; items: DeadLetter[] }>(`/admin/${service}/dlq?includeReplayed=true&limit=30`).then(setDlq).catch(() => setDlq(null));
  }, [service]);

  useEffect(() => {
    loadStats();
    api<ProviderSettings>('/payments/admin/provider').then(setProvider).catch((e: Error) => setError(e.message));
    const t = setInterval(loadStats, 3000);
    return () => clearInterval(t);
  }, [loadStats]);

  useEffect(loadDlq, [loadDlq]);

  const saveProvider = async (next: ProviderSettings) => {
    try {
      setProvider(await api<ProviderSettings>('/payments/admin/provider', { method: 'PUT', body: JSON.stringify(next) }));
      setSaved('Provider behaviour saved. New charges use it right away.');
      setTimeout(() => setSaved(null), 3000);
    } catch (e) {
      setError((e as Error).message);
    }
  };

  const toggleFreeze = async (a: Account) => {
    await api(`/ledger/accounts/${a.code}/${a.status === 'FROZEN' ? 'unfreeze' : 'freeze'}`, { method: 'POST' });
    loadStats();
  };

  const replay = async (id: number) => {
    await api(`/admin/${service}/dlq/${id}/replay`, { method: 'POST' });
    loadDlq();
  };

  const inFlight = stats ? (stats.orders.PENDING ?? 0) + (stats.orders.STOCK_RESERVED ?? 0) + (stats.orders.PAID ?? 0) : 0;
  const merchants = accounts.filter((a) => a.code.startsWith('merchant:'));

  return (
    <div className="stack">
      <div className="page-head">
        <div>
          <h1>Operations</h1>
          <p className="lede">Watch orders settle, make the payment provider misbehave, and handle messages that could not be processed.</p>
        </div>
      </div>
      {error && <div className="error" role="alert">{error}</div>}

      <section className="stack" style={{ gap: 12 }}>
        <h2>Right now</h2>
        <div className="kv">
          <div><span>In flight</span><strong>{inFlight}</strong></div>
          <div><span>Confirmed</span><strong>{stats?.orders.CONFIRMED ?? '-'}</strong></div>
          <div><span>Cancelled</span><strong>{stats?.orders.CANCELLED ?? '-'}</strong></div>
          <div><span>Refunded</span><strong>{stats?.orders.REFUNDED ?? '-'}</strong></div>
          <div><span>Sagas undoing</span><strong>{stats?.sagas.COMPENSATING ?? '-'}</strong></div>
          <div><span>Sagas needing review</span><strong>{stats?.sagas.FAILED ?? '-'}</strong></div>
        </div>
      </section>

      <section className="section stack" style={{ gap: 14 }}>
        <div className="row" style={{ justifyContent: 'space-between' }}>
          <div>
            <h2 style={{ margin: 0 }}>Payment provider behaviour</h2>
            <p className="small muted" style={{ margin: '4px 0 0' }}>Turn these up, place orders, then run reconciliation: nothing is lost and nobody is charged twice.</p>
          </div>
          <div className="row">
            <button className="ghost" onClick={() => provider && saveProvider({ ...provider, failurePercent: 0, timeoutPercent: 0, asyncPercent: 0, duplicateWebhooks: 0, latencyMs: 20 })}>
              Make it reliable
            </button>
            <button onClick={() => provider && saveProvider({ ...provider, failurePercent: 15, timeoutPercent: 15, asyncPercent: 30, duplicateWebhooks: 2, latencyMs: 150 })}>
              Make it unreliable
            </button>
          </div>
        </div>
        {saved && <div className="notice" role="status">{saved}</div>}
        {provider && (
          <div className="knobs">
            {KNOBS.map((k) => (
              <label key={k.key} className="knob">
                {k.label} <span className="hint">{k.hint}</span>
                <output>{provider[k.key]}{k.unit}</output>
                <input type="range" min={0} max={k.max} step={k.key === 'latencyMs' ? 10 : 1} value={provider[k.key]}
                  onChange={(e) => setProvider({ ...provider, [k.key]: Number(e.target.value) })}
                  onMouseUp={() => saveProvider(provider)} onKeyUp={() => saveProvider(provider)} onTouchEnd={() => saveProvider(provider)} />
              </label>
            ))}
          </div>
        )}
      </section>

      <section className="section">
        <h2>Merchant accounts</h2>
        <p className="small muted">Freezing a merchant makes the ledger refuse its captures, so orders are refunded and stock is released.</p>
        <table>
          <thead><tr><th>Account</th><th className="num">Balance</th><th className="num">Action</th></tr></thead>
          <tbody>
            {merchants.map((a) => (
              <tr key={a.code}>
                <td>{a.code}</td>
                <td className="num">{formatMoney(a.balanceMinor, a.currency)}</td>
                <td className="num">
                  <button className={a.status === 'FROZEN' ? 'primary' : 'ghost'} onClick={() => toggleFreeze(a)}>
                    {a.status === 'FROZEN' ? 'Unfreeze' : 'Freeze'}
                  </button>
                </td>
              </tr>
            ))}
            {merchants.length === 0 && <tr><td colSpan={3} className="empty">Merchant accounts appear after their first confirmed order.</td></tr>}
          </tbody>
        </table>
      </section>

      <section className="section">
        <h2>Dead letters</h2>
        <p className="small muted">Messages that failed all retries. Fix the cause, then replay: consumers are idempotent, so a replay never applies twice.</p>
        <div className="tabs" role="tablist">
          {SERVICES.map((s) => (
            <button key={s} role="tab" aria-selected={s === service} className={s === service ? 'on' : ''} onClick={() => setService(s)}>{s}</button>
          ))}
        </div>
        <table>
          <thead><tr><th>Message</th><th>Error</th><th className="num">Tries</th><th className="num">Failed</th><th className="num" /></tr></thead>
          <tbody>
            {dlq?.items.map((d) => (
              <tr key={d.id}>
                <td><strong>{d.eventType ?? 'unreadable message'}</strong><div className="small muted">{d.originalTopic}</div></td>
                <td className="small">{d.error}</td>
                <td className="num">{d.attempts}</td>
                <td className="num muted">{timeAgo(d.failedAt)}</td>
                <td className="num">
                  <button className="ghost" onClick={() => replay(d.id)}>{d.replayCount ? `Replay again (${d.replayCount})` : 'Replay'}</button>
                </td>
              </tr>
            ))}
            {dlq && dlq.items.length === 0 && <tr><td colSpan={5} className="empty">No dead letters for {service}-service.</td></tr>}
            {!dlq && <tr><td colSpan={5} className="empty">Could not reach {service}-service.</td></tr>}
          </tbody>
        </table>
      </section>
    </div>
  );
}
