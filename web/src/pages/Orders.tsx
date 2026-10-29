import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { api, isAdmin, type Order, type OrderView, type Session } from '../api';
import { formatMoney, shortId, timeAgo } from '../money';
import { StatusChip } from '../components/StatusChip';

interface Row {
  id: string;
  customer: string;
  merchant: string;
  status: string;
  amountMinor: number;
  currency: string;
  items: number;
  createdAt: string;
}

/**
 * Customers read their history from the query service (CQRS read model); operators read the write side directly.
 * Both refresh every two seconds, so in-flight orders visibly settle.
 */
export function Orders({ session }: { session: Session }) {
  const admin = isAdmin(session);
  const [rows, setRows] = useState<Row[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const navigate = useNavigate();

  useEffect(() => {
    let alive = true;
    const load = async () => {
      try {
        const next: Row[] = admin
          ? (await api<Order[]>('/orders?limit=100')).map((o) => ({
              id: o.id, customer: o.customerId, merchant: o.merchantId, status: o.status, amountMinor: o.amountMinor,
              currency: o.currency, items: o.items.reduce((n, i) => n + i.quantity, 0), createdAt: o.createdAt,
            }))
          : (await api<OrderView[]>(`/customers/${session.customerId}/orders?limit=100`)).map((o) => ({
              id: o.orderId, customer: session.customerId, merchant: o.merchantId, status: o.status,
              amountMinor: o.amountMinor, currency: o.currency, items: o.itemCount, createdAt: o.createdAt,
            }));
        if (alive) {
          setRows(next);
          setError(null);
        }
      } catch (e) {
        if (alive) setError((e as Error).message);
      }
    };
    load();
    const t = setInterval(load, 2000);
    return () => {
      alive = false;
      clearInterval(t);
    };
  }, [admin, session.customerId]);

  return (
    <div className="stack">
      <div className="page-head">
        <div>
          <h1>{admin ? 'All orders' : 'My orders'}</h1>
          <p className="lede">
            {admin
              ? 'Live from order-service. Open an order to see its saga step by step.'
              : 'Your order history, served from a read model that follows the order events.'}
          </p>
        </div>
        <Link to="/shop" className="btn">New order</Link>
      </div>
      {error && <div className="error" role="alert">{error}</div>}
      <table>
        <thead>
          <tr>
            <th>Order</th>
            {admin && <th>Customer</th>}
            <th>Store</th>
            <th>Status</th>
            <th className="num">Items</th>
            <th className="num">Amount</th>
            <th className="num">Placed</th>
          </tr>
        </thead>
        <tbody>
          {rows?.map((r) => (
            <tr key={r.id} className="click" onClick={() => navigate(`/orders/${r.id}`)}>
              <td><Link to={`/orders/${r.id}`} onClick={(e) => e.stopPropagation()}>{shortId(r.id)}</Link></td>
              {admin && <td>{r.customer}</td>}
              <td>{r.merchant}</td>
              <td><StatusChip status={r.status} /></td>
              <td className="num">{r.items}</td>
              <td className="num">{formatMoney(r.amountMinor, r.currency)}</td>
              <td className="num muted">{timeAgo(r.createdAt)}</td>
            </tr>
          ))}
          {rows && rows.length === 0 && (
            <tr><td colSpan={7} className="empty">No orders yet. Place one from the shop to see it travel through the saga.</td></tr>
          )}
          {!rows && !error && <tr><td colSpan={7} className="empty">Loading orders…</td></tr>}
        </tbody>
      </table>
    </div>
  );
}
