import { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { api, ApiError, type Order, type Product, type Session } from '../api';
import { formatMoney } from '../money';

type Cart = Record<string, number>;

export function Shop({ session }: { session: Session }) {
  const [products, setProducts] = useState<Product[]>([]);
  const [cart, setCart] = useState<Cart>({});
  const [error, setError] = useState<string | null>(null);
  const [placing, setPlacing] = useState(false);
  const idempotencyKey = useRef(crypto.randomUUID());
  const navigate = useNavigate();

  useEffect(() => {
    api<Product[]>('/inventory/products').then(setProducts).catch((e: Error) => setError(e.message));
  }, []);

  const lines = useMemo(() => products.filter((p) => cart[p.sku]).map((p) => ({ product: p, quantity: cart[p.sku] })), [products, cart]);
  const merchant = lines[0]?.product.merchantId;
  const total = lines.reduce((sum, l) => sum + l.product.priceMinor * l.quantity, 0);
  const merchants = [...new Set(products.map((p) => p.merchantId))];

  const change = (sku: string, delta: number) =>
    setCart((c) => {
      const next = { ...c, [sku]: Math.max(0, (c[sku] ?? 0) + delta) };
      if (!next[sku]) delete next[sku];
      return next;
    });

  const place = async () => {
    setPlacing(true);
    setError(null);
    try {
      const order = await api<Order>('/orders', {
        method: 'POST',
        idempotencyKey: idempotencyKey.current, // a double click or a retry creates one order, not two
        body: JSON.stringify({
          merchantId: merchant,
          currency: 'USD',
          items: lines.map((l) => ({ sku: l.product.sku, quantity: l.quantity, unitPriceMinor: l.product.priceMinor })),
        }),
      });
      idempotencyKey.current = crypto.randomUUID();
      setCart({});
      navigate(`/orders/${order.id}`);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Could not place the order.');
    } finally {
      setPlacing(false);
    }
  };

  return (
    <div className="split">
      <div className="stack">
        <div className="page-head">
          <div>
            <h1>Shop</h1>
            <p className="lede">Hello {session.username}. One cart holds items from one store, because each order pays one merchant.</p>
          </div>
        </div>
        {error && <div className="error" role="alert">{error}</div>}
        {merchants.map((m) => (
          <section key={m} className="stack" style={{ gap: 14 }}>
            <h2>{m === 'acme' ? 'Acme Coffee' : m === 'globex' ? 'Globex Electronics' : m}</h2>
            <div className="catalog">
              {products.filter((p) => p.merchantId === m).map((p) => {
                const inCart = cart[p.sku] ?? 0;
                const otherStore = merchant !== undefined && merchant !== p.merchantId;
                const stockPct = Math.min(100, Math.round((p.available / Math.max(1, p.available + p.allocated)) * 100));
                return (
                  <article key={p.sku} className="product">
                    <span className="merchant-tag">{p.sku}</span>
                    <h3>{p.name}</h3>
                    <span className="small muted">{p.description}</span>
                    <span className="price">{formatMoney(p.priceMinor, p.currency)}</span>
                    <div className="stockbar" aria-hidden="true"><span style={{ width: `${stockPct}%` }} /></div>
                    <div className="meta">
                      <span>{p.available} in stock</span>
                      <span>{p.allocated} sold</span>
                    </div>
                    <button className={inCart ? 'ghost' : ''} disabled={p.available <= inCart || otherStore} onClick={() => change(p.sku, 1)}
                      title={otherStore ? 'Your cart holds items from another store' : undefined}>
                      {inCart ? `Add another (${inCart} in cart)` : 'Add to cart'}
                    </button>
                  </article>
                );
              })}
            </div>
          </section>
        ))}
      </div>

      <aside className="cart" aria-label="Cart">
        <h2>Cart</h2>
        {lines.length === 0 && <p className="muted small">Add something from a store to start an order.</p>}
        {lines.map((l) => (
          <div className="cart-line" key={l.product.sku}>
            <span>{l.product.name}</span>
            <span className="qty">
              <button aria-label={`Remove one ${l.product.name}`} onClick={() => change(l.product.sku, -1)}>−</button>
              <span>{l.quantity}</span>
              <button aria-label={`Add one ${l.product.name}`} disabled={l.quantity >= l.product.available} onClick={() => change(l.product.sku, 1)}>+</button>
            </span>
            <span className="right">{formatMoney(l.product.priceMinor * l.quantity, 'USD')}</span>
          </div>
        ))}
        <div className="total">
          <span>Total</span>
          <span>{formatMoney(total, 'USD')}</span>
        </div>
        <button className="primary" disabled={!lines.length || placing} onClick={place}>
          {placing ? 'Placing order…' : `Pay ${formatMoney(total, 'USD')}`}
        </button>
        <p className="small muted">
          The order is accepted at once and confirmed a moment later, after stock, payment and the ledger agree.
        </p>
      </aside>
    </div>
  );
}
