// Thin client for the LedgerFlow gateway. Every call goes to /api (same origin; proxied in dev and by nginx).

export interface Session {
  accessToken: string;
  expiresAt: string;
  customerId: string;
  username: string;
  email: string;
  roles: string[];
}

const KEY = 'ledgerflow.session';

export function loadSession(): Session | null {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return null;
    const s = JSON.parse(raw) as Session;
    return new Date(s.expiresAt).getTime() > Date.now() ? s : null;
  } catch {
    return null;
  }
}

export function saveSession(s: Session | null) {
  try {
    if (s) localStorage.setItem(KEY, JSON.stringify(s));
    else localStorage.removeItem(KEY);
  } catch {
    // storage unavailable (private mode): the session lives only in memory
  }
}

export class ApiError extends Error {
  constructor(public status: number, message: string, public body?: unknown) {
    super(message);
  }
}

let current: Session | null = loadSession();
let onUnauthorized: () => void = () => {};

export function setSession(s: Session | null) {
  current = s;
  saveSession(s);
}

export function onSessionExpired(handler: () => void) {
  onUnauthorized = handler;
}

export async function api<T>(path: string, init: RequestInit & { idempotencyKey?: string } = {}): Promise<T> {
  const headers = new Headers(init.headers);
  if (init.body && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
  if (current) headers.set('Authorization', `Bearer ${current.accessToken}`);
  if (init.idempotencyKey) headers.set('Idempotency-Key', init.idempotencyKey);
  const res = await fetch(`/api${path}`, { ...init, headers });
  const text = await res.text();
  const body = text ? safeJson(text) : null;
  if (res.status === 401 && current) {
    setSession(null);
    onUnauthorized();
  }
  if (!res.ok) {
    const detail =
      (body && typeof body === 'object' && ('detail' in body ? (body as { detail: string }).detail : (body as { error?: string }).error)) ||
      `${res.status} ${res.statusText}`;
    throw new ApiError(res.status, String(detail), body);
  }
  return body as T;
}

function safeJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

export const isAdmin = (s: Session | null) => !!s && s.roles.includes('ADMIN');

// ---------------------------------------------------------------- types returned by the services

export interface Product {
  sku: string;
  name: string;
  description: string;
  merchantId: string;
  priceMinor: number;
  currency: string;
  price: string;
  available: number;
  allocated: number;
}

export interface TimelineEntry {
  step: string;
  action: string;
  detail: string | null;
  at: string;
}

export interface Saga {
  id: string;
  type: 'ORDER_FULFILLMENT' | 'ORDER_REFUND';
  state: 'RUNNING' | 'COMPENSATING' | 'COMPLETED' | 'COMPENSATED' | 'FAILED';
  step: string;
  attempts: number;
  deadlineAt: string | null;
  failureReason: string | null;
  createdAt: string;
  completedAt: string | null;
  timeline: TimelineEntry[];
}

export type OrderStatus = 'PENDING' | 'STOCK_RESERVED' | 'PAID' | 'CONFIRMED' | 'CANCELLED' | 'REFUNDED';

export interface Order {
  id: string;
  customerId: string;
  merchantId: string;
  status: OrderStatus;
  statusReason: string | null;
  amountMinor: number;
  currency: string;
  amount: string;
  items: { sku: string; quantity: number; unitPriceMinor: number }[];
  version: number;
  createdAt: string;
  updatedAt: string;
  sagas: Saga[];
}

export interface OrderView {
  orderId: string;
  status: OrderStatus;
  amountMinor: number;
  currency: string;
  itemCount: number;
  merchantId: string;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface Account {
  code: string;
  name: string;
  type: string;
  currency: string;
  status: 'ACTIVE' | 'FROZEN';
  balanceMinor: number;
  debitsMinor: number;
  creditsMinor: number;
}

export interface JournalEntry {
  id: string;
  externalRef: string;
  orderId: string | null;
  kind: 'CAPTURE' | 'REFUND' | 'REVERSAL';
  currency: string;
  description: string;
  createdAt: string;
  lines: { account: string; direction: 'DEBIT' | 'CREDIT'; amountMinor: number; currency: string }[];
}

export interface Reconciliation {
  id: string;
  startedAt: string;
  finishedAt: string;
  status: 'OK' | 'DISCREPANCIES' | 'ERROR';
  summary: Record<string, unknown>;
  discrepancies: { type: string; orderId: string | null; detail: string }[];
}

export interface ProviderSettings {
  failurePercent: number;
  timeoutPercent: number;
  asyncPercent: number;
  duplicateWebhooks: number;
  latencyMs: number;
  asyncDelayMs: number;
}

export interface DeadLetter {
  id: number;
  consumer: string;
  eventId: string | null;
  eventType: string | null;
  originalTopic: string;
  key: string | null;
  error: string | null;
  attempts: number;
  failedAt: string;
  replayedAt: string | null;
  replayCount: number;
}
