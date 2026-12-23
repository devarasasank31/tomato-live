import { useCallback, useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/client';
import type { AdminStats } from '../api/types';
import { ErrorState, LoadingState, Panel } from '../components/states';

const POLL_MS = 5000;

/** Fixed palette per status — the same hues the order badges use. */
const STATUS_COLORS: Record<string, string> = {
  PLACED: '#c99a1e',
  ACCEPTED: '#e0b400',
  READY: '#a07800',
  PICKED_UP: '#1f5fa8',
  DELIVERED: '#1c7a4b',
  CANCELLED: '#b3261e',
};

function Stat({
  label,
  value,
  tone,
}: {
  label: string;
  value: number;
  tone?: 'bad' | 'warn';
}) {
  return (
    <div className="stat">
      <div className="label">{label}</div>
      <div className={`value${tone ? ` ${tone}` : ''}`}>{value}</div>
    </div>
  );
}

/**
 * Dispatch health: outbox backlog, pending offers, dead letters and rider
 * availability — the numbers an on-call operator checks first. Every value
 * comes straight from `GET /api/admin/stats`; nothing here is estimated.
 */
export function DispatchPage() {
  const [stats, setStats] = useState<AdminStats | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tick, setTick] = useState(0);
  const mounted = useRef(true);

  const load = useCallback(async () => {
    try {
      const data = await apiFetch<AdminStats>('/api/admin/stats');
      if (mounted.current) {
        setStats(data);
        setError(null);
      }
    } catch (loadError) {
      if (mounted.current) {
        setError(
          loadError instanceof Error ? loadError.message : 'Failed to load stats',
        );
      }
    }
  }, []);

  useEffect(() => {
    mounted.current = true;
    void load();
    const timer = setInterval(() => {
      if (!document.hidden) {
        void load();
      }
    }, POLL_MS);
    return () => {
      mounted.current = false;
      clearInterval(timer);
    };
  }, [load, tick]);

  if (!stats && !error) {
    return <LoadingState label="Loading dispatch health…" />;
  }
  if (!stats && error) {
    return <ErrorState message={error} onRetry={() => setTick((n) => n + 1)} />;
  }
  if (!stats) {
    return null;
  }

  const totalOrders = Object.values(stats.ordersByStatus).reduce((a, b) => a + b, 0);
  const barEntries = Object.entries(stats.ordersByStatus).filter(([, n]) => n > 0);

  return (
    <>
      <div className="page-head">
        <div>
          <h1>Dispatch health</h1>
          <span className="subtitle">
            {error ? `refresh failed: ${error} — last loaded values shown` : 'live counters'}
          </span>
        </div>
        <button type="button" onClick={() => setTick((n) => n + 1)}>
          Refresh
        </button>
      </div>

      <div className="stat-grid" style={{ marginBottom: 14 }}>
        <Stat label="Pending offers" value={stats.pendingOffers} tone="warn" />
        <Stat
          label="Unpublished outbox"
          value={stats.unpublishedOutbox}
          tone={stats.unpublishedOutbox > 0 ? 'warn' : undefined}
        />
        <Stat
          label="Dead letters"
          value={stats.deadLetters}
          tone={stats.deadLetters > 0 ? 'bad' : undefined}
        />
        <Stat
          label="Riders online"
          value={stats.onlineRiders}
        />
        <Stat label="Riders total" value={stats.totalRiders} />
      </div>

      <Panel title={`Orders by status (${totalOrders} total)`}>
        <div className="panel-body">
          {totalOrders === 0 ? (
            <div className="state" role="status">
              No orders in the system yet
            </div>
          ) : (
            <>
              <div className="status-bar" role="img" aria-label="Order status distribution">
                {barEntries.map(([status, count]) => (
                  <span
                    key={status}
                    title={`${status}: ${count}`}
                    style={{
                      width: `${(count / totalOrders) * 100}%`,
                      background: STATUS_COLORS[status] ?? '#8a8a84',
                    }}
                  />
                ))}
              </div>
              <div className="status-legend">
                {barEntries.map(([status, count]) => (
                  <span key={status}>
                    <i
                      style={{
                        background: STATUS_COLORS[status] ?? '#8a8a84',
                      }}
                    />
                    {status.replace('_', ' ')}: {count}
                  </span>
                ))}
              </div>
            </>
          )}
        </div>
      </Panel>

      <Panel title="Reading this page">
        <div className="panel-body subtitle">
          <strong>Pending offers</strong> — dispatch offers waiting for a rider
          (30 s each).{' '}
          <strong>Unpublished outbox</strong> — domain events not yet relayed to
          Redis Streams; sustained growth means the relay is stuck.{' '}
          <strong>Dead letters</strong> — events that failed delivery after every
          retry and need investigation (ids:{' '}
          {stats.deadLetters > 0 ? 'see logs / dispatch_dead_letters' : 'none'}).
          This page reads <span className="num">GET /api/admin/stats</span>.
        </div>
      </Panel>
    </>
  );
}
