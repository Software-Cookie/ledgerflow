import { useState, type FormEvent } from 'react';
import { api, ApiError, type Session } from '../api';

const DEMO = [
  { username: 'alice', password: 'password', role: 'Customer' },
  { username: 'bob', password: 'password', role: 'Customer' },
  { username: 'admin', password: 'admin', role: 'Operator: ledger, chaos controls, DLQ' },
];

export function Login({ onSignIn }: { onSignIn: (s: Session) => void }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (u = username, p = password, e?: FormEvent) => {
    e?.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onSignIn(await api<Session>('/auth/login', { method: 'POST', body: JSON.stringify({ username: u, password: p }) }));
    } catch (err) {
      setError(err instanceof ApiError && err.status === 401 ? 'Wrong username or password.' : 'The gateway is not reachable. Is the stack running?');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="login">
      <section className="pitch">
        <div>
          <h1>Every payment, accounted for.</h1>
          <p>
            Place an order and watch it move through stock, card and ledger. If any step fails, LedgerFlow undoes the
            earlier ones, and the books still balance to the cent.
          </p>
        </div>
        <svg viewBox="0 0 520 150" aria-hidden="true">
          <line x1="30" y1="40" x2="490" y2="40" stroke="#2a303b" strokeWidth="3" />
          <line x1="30" y1="40" x2="300" y2="40" stroke="#1F4FD8" strokeWidth="3" />
          {[30, 175, 320, 490].map((x, i) => (
            <circle key={x} cx={x} cy="40" r="10" fill={i < 2 ? '#1F4FD8' : i === 2 ? '#fff' : '#0F1218'} stroke={i === 3 ? '#2a303b' : '#1F4FD8'} strokeWidth="3" />
          ))}
          <path d="M320 54 C320 110 320 110 290 110 L40 110" stroke="#fff" strokeWidth="2" strokeDasharray="6 5" fill="none" />
          <text x="30" y="16" fill="#b9c0cc" fontSize="12" textAnchor="middle">stock</text>
          <text x="175" y="16" fill="#b9c0cc" fontSize="12" textAnchor="middle">card</text>
          <text x="320" y="16" fill="#b9c0cc" fontSize="12" textAnchor="middle">ledger</text>
          <text x="180" y="134" fill="#b9c0cc" fontSize="12" textAnchor="middle">refund, then release stock</text>
        </svg>
      </section>
      <form onSubmit={(e) => submit(username, password, e)}>
        <h2>Sign in</h2>
        {error && <div className="error" role="alert">{error}</div>}
        <label>
          Username
          <input autoComplete="username" value={username} onChange={(e) => setUsername(e.target.value)} required />
        </label>
        <label>
          Password
          <input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required />
        </label>
        <button className="primary" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
        <div className="demo-users">
          <span className="small muted">Demo accounts</span>
          {DEMO.map((d) => (
            <button type="button" key={d.username} className="ghost" disabled={busy} onClick={() => submit(d.username, d.password)}>
              <span>{d.username}</span>
              <span className="small muted">{d.role}</span>
            </button>
          ))}
        </div>
      </form>
    </div>
  );
}
