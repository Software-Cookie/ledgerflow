import { useCallback, useEffect, useState } from 'react';
import { api, type Account, type JournalEntry, type Reconciliation } from '../api';
import { clock, formatMoney } from '../money';
import { StatusChip } from '../components/StatusChip';
import { EntryCard } from './OrderDetail';

interface TrialBalance {
  currency: string;
  debits: number;
  credits: number;
}

export function Ledger() {
  const [accounts, setAccounts] = useState<Account[]>([]);
  const [entries, setEntries] = useState<JournalEntry[]>([]);
  const [trial, setTrial] = useState<TrialBalance[]>([]);
  const [recon, setRecon] = useState<Reconciliation | null>(null);
  const [running, setRunning] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      const [a, e, t] = await Promise.all([
        api<Account[]>('/ledger/accounts'),
        api<JournalEntry[]>('/ledger/entries?limit=12'),
        api<TrialBalance[]>('/ledger/trial-balance'),
      ]);
      setAccounts(a);
      setEntries(e);
      setTrial(t);
      api<Reconciliation>('/ledger/reconciliation/runs/latest').then(setRecon).catch(() => setRecon(null));
      setError(null);
    } catch (err) {
      setError((err as Error).message);
    }
  }, []);

  useEffect(() => {
    load();
    const t = setInterval(load, 4000);
    return () => clearInterval(t);
  }, [load]);

  const reconcile = async () => {
    setRunning(true);
    try {
      setRecon(await api<Reconciliation>('/ledger/reconciliation/runs', { method: 'POST' }));
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setRunning(false);
    }
  };

  return (
    <div className="stack">
      <div className="page-head">
        <div>
          <h1>Ledger</h1>
          <p className="lede">
            Double-entry books. Every entry's debits equal its credits, which Postgres itself enforces at commit, and nothing
            is ever edited: mistakes are corrected with reversing entries.
          </p>
        </div>
      </div>
      {error && <div className="error" role="alert">{error}</div>}

      <section className="stack" style={{ gap: 14 }}>
        <h2>Trial balance</h2>
        {trial.length === 0 && <p className="muted small">No postings yet.</p>}
        <div className="tbal">
          {trial.map((t) => (
            <div key={t.currency}>
              <span className="small muted">{t.currency} debits = credits</span>
              <strong>{formatMoney(t.debits, t.currency)} = {formatMoney(t.credits, t.currency)}</strong>
              <StatusChip status={t.debits === t.credits ? 'OK' : 'DISCREPANCIES'} />
            </div>
          ))}
        </div>
      </section>

      <section className="section stack" style={{ gap: 14 }}>
        <div className="row" style={{ justifyContent: 'space-between' }}>
          <h2 style={{ margin: 0 }}>Reconciliation</h2>
          <button className="primary" onClick={reconcile} disabled={running}>{running ? 'Checking…' : 'Run reconciliation now'}</button>
        </div>
        {recon ? (
          <div className="stack" style={{ gap: 12 }}>
            <div className="recon-ok">
              <div className={`seal ${recon.status === 'OK' ? '' : 'bad'}`} aria-hidden="true">{recon.status === 'OK' ? '✓' : '!'}</div>
              <div>
                <strong>{recon.status === 'OK' ? 'Books, payments and orders agree' : `${recon.discrepancies.length} discrepancies found`}</strong>
                <div className="small muted">
                  Checked {String(recon.summary.ordersChecked ?? 0)} finished orders against payments, provider charges and
                  the journal at {clock(recon.finishedAt)}.
                </div>
              </div>
            </div>
            {recon.discrepancies.length > 0 && (
              <table>
                <thead><tr><th>Problem</th><th>Order</th><th>Detail</th></tr></thead>
                <tbody>
                  {recon.discrepancies.map((d, i) => (
                    <tr key={i}><td>{d.type.replaceAll('_', ' ').toLowerCase()}</td><td>{d.orderId?.slice(0, 8) ?? '-'}</td><td className="small">{d.detail}</td></tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        ) : (
          <p className="muted small">No run yet. The job also runs on a schedule; start one now to check the books.</p>
        )}
      </section>

      <section className="section">
        <h2>Accounts</h2>
        <table>
          <thead>
            <tr><th>Account</th><th>Type</th><th>Status</th><th className="num">Debits</th><th className="num">Credits</th><th className="num">Balance</th></tr>
          </thead>
          <tbody>
            {accounts.map((a) => (
              <tr key={a.code}>
                <td><strong>{a.code}</strong><div className="small muted">{a.name}</div></td>
                <td className="small">{a.type.replace('_', '-').toLowerCase()}</td>
                <td><StatusChip status={a.status} /></td>
                <td className="num dr">{formatMoney(a.debitsMinor, a.currency)}</td>
                <td className="num cr">{formatMoney(a.creditsMinor, a.currency)}</td>
                <td className="num"><strong>{formatMoney(a.balanceMinor, a.currency)}</strong></td>
              </tr>
            ))}
            {accounts.length === 0 && <tr><td colSpan={6} className="empty">Accounts appear with the first confirmed order.</td></tr>}
          </tbody>
        </table>
      </section>

      <section className="section stack" style={{ gap: 12 }}>
        <h2>Latest journal entries</h2>
        {entries.map((e) => <EntryCard key={e.id} entry={e} />)}
        {entries.length === 0 && <p className="muted small">No entries yet.</p>}
      </section>
    </div>
  );
}
