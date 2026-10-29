import { useEffect, useState } from 'react';
import { Navigate, NavLink, Route, Routes, useNavigate } from 'react-router-dom';
import { isAdmin, loadSession, onSessionExpired, setSession, type Session } from './api';
import { Login } from './pages/Login';
import { Shop } from './pages/Shop';
import { Orders } from './pages/Orders';
import { OrderDetail } from './pages/OrderDetail';
import { Ledger } from './pages/Ledger';
import { Operations } from './pages/Operations';

export function App() {
  const [session, setLocal] = useState<Session | null>(loadSession());
  const navigate = useNavigate();

  useEffect(() => {
    onSessionExpired(() => {
      setLocal(null);
      navigate('/login');
    });
  }, [navigate]);

  const signIn = (s: Session) => {
    setSession(s);
    setLocal(s);
    navigate(isAdmin(s) ? '/operations' : '/shop');
  };
  const signOut = () => {
    setSession(null);
    setLocal(null);
    navigate('/login');
  };

  if (!session) {
    return (
      <Routes>
        <Route path="*" element={<Login onSignIn={signIn} />} />
      </Routes>
    );
  }

  const admin = isAdmin(session);
  return (
    <div className="shell">
      <nav className="rail" aria-label="Main">
        <div className="brand">
          <svg width="26" height="26" viewBox="0 0 32 32" aria-hidden="true">
            <rect width="32" height="32" rx="7" fill="#fff" />
            <path d="M9 8v16h14" stroke="#0F1218" strokeWidth="3" fill="none" strokeLinecap="round" />
            <path d="M14 18l4-4 4 4" stroke="#1F4FD8" strokeWidth="3" fill="none" strokeLinecap="round" strokeLinejoin="round" />
          </svg>
          LedgerFlow
        </div>
        <NavLink to="/shop">Shop</NavLink>
        <NavLink to="/orders">{admin ? 'Orders' : 'My orders'}</NavLink>
        {admin && (
          <>
            <div className="group">Back office</div>
            <NavLink to="/ledger">Ledger</NavLink>
            <NavLink to="/operations">Operations</NavLink>
          </>
        )}
        <div className="who">
          <div>
            <strong>{session.username}</strong>
            <span className="small">{admin ? 'Operator' : 'Customer'}</span>
          </div>
          <button className="ghost" onClick={signOut}>Sign out</button>
        </div>
      </nav>
      <main>
        <Routes>
          <Route path="/shop" element={<Shop session={session} />} />
          <Route path="/orders" element={<Orders session={session} />} />
          <Route path="/orders/:id" element={<OrderDetail session={session} />} />
          {admin && <Route path="/ledger" element={<Ledger />} />}
          {admin && <Route path="/operations" element={<Operations />} />}
          <Route path="*" element={<Navigate to={admin ? '/operations' : '/shop'} replace />} />
        </Routes>
      </main>
    </div>
  );
}
