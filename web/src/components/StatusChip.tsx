import type { OrderStatus } from '../api';

// Shape and fill carry the meaning so the palette stays blue / black / white.
const STYLE: Record<string, { cls: string; label: string }> = {
  PENDING: { cls: 'flight', label: 'Pending' },
  STOCK_RESERVED: { cls: 'flight', label: 'Stock reserved' },
  PAID: { cls: 'flight', label: 'Paid' },
  CONFIRMED: { cls: 'done', label: 'Confirmed' },
  CANCELLED: { cls: 'undone', label: 'Cancelled' },
  REFUNDED: { cls: 'reversed', label: 'Refunded' },
  RUNNING: { cls: 'flight', label: 'Running' },
  COMPENSATING: { cls: 'flight', label: 'Undoing' },
  COMPLETED: { cls: 'done', label: 'Completed' },
  COMPENSATED: { cls: 'undone', label: 'Undone' },
  FAILED: { cls: 'reversed', label: 'Needs review' },
  OK: { cls: 'done', label: 'Balanced' },
  DISCREPANCIES: { cls: 'reversed', label: 'Discrepancies' },
  ERROR: { cls: 'undone', label: 'Could not run' },
  ACTIVE: { cls: 'done', label: 'Active' },
  FROZEN: { cls: 'reversed', label: 'Frozen' },
};

export function StatusChip({ status }: { status: OrderStatus | string }) {
  const s = STYLE[status] ?? { cls: 'flight', label: status };
  return <span className={`chip ${s.cls}`}>{s.label}</span>;
}
