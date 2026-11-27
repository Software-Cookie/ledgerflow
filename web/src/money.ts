// Money arrives as integer minor units. Formatting divides with BigInt-free integer math, never floats.
const DIGITS: Record<string, number> = { JPY: 0, KRW: 0, KWD: 3, BHD: 3 };

export function formatMoney(minor: number, currency: string): string {
  const digits = DIGITS[currency] ?? 2;
  const negative = minor < 0;
  const abs = Math.abs(minor);
  const unit = 10 ** digits;
  const major = Math.trunc(abs / unit);
  const fraction = digits ? '.' + String(abs % unit).padStart(digits, '0') : '';
  const grouped = major.toString().replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  return `${negative ? '−' : ''}${currencySymbol(currency)}${grouped}${fraction}`;
}

function currencySymbol(c: string) {
  return c === 'USD' ? '$' : c === 'EUR' ? '€' : c === 'INR' ? '₹' : c + ' ';
}

export function shortId(id: string) {
  return id.slice(0, 8).toUpperCase();
}

export function timeAgo(iso: string): string {
  const s = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 1000));
  if (s < 60) return `${s}s ago`;
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(iso).toLocaleDateString();
}

export function clock(iso: string): string {
  return new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
}
