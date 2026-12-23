/** Display formatters. Amounts are integer cents; durations are seconds. */

export function formatMoney(cents: number, currency = 'USD'): string {
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency,
  }).format(cents / 100);
}

/** `147` → `2 min`; `45` → `<1 min`; `null` → `—`. */
export function formatEta(seconds: number | null): string {
  if (seconds === null || seconds === undefined) {
    return '—';
  }
  if (seconds < 60) {
    return '<1 min';
  }
  return `${Math.round(seconds / 60)} min`;
}

/** `2140` → `2.1 km`; `320` → `320 m`; `null` → `—`. */
export function formatDistance(meters: number | null): string {
  if (meters === null || meters === undefined) {
    return '—';
  }
  if (meters < 1000) {
    return `${Math.round(meters)} m`;
  }
  return `${(meters / 1000).toFixed(1)} km`;
}

/** ISO timestamp → `14:03:25`; null → `—`. */
export function formatTime(iso: string | null): string {
  if (!iso) {
    return '—';
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  return date.toLocaleTimeString('en-GB', { hour12: false });
}

/** Short order id for dense tables: first 8 characters. */
export function shortId(id: string): string {
  return id.slice(0, 8);
}
