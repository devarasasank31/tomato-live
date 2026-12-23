import { useCallback, useEffect, useRef, useState } from 'react';
import { apiFetch } from '../api/client';
import type { Rider } from '../api/types';
import { EmptyState, ErrorState, LoadingState, Panel, StatusBadge } from '../components/states';
import { shortId } from '../format';

const POLL_MS = 5000;

/** Fleet roster: capacity, live load and last known position per rider. */
export function RidersPage() {
  const [riders, setRiders] = useState<Rider[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tick, setTick] = useState(0);
  const mounted = useRef(true);

  const load = useCallback(async () => {
    try {
      const data = await apiFetch<Rider[]>('/api/admin/riders');
      if (mounted.current) {
        setRiders(data);
        setError(null);
      }
    } catch (loadError) {
      if (mounted.current) {
        setError(
          loadError instanceof Error ? loadError.message : 'Failed to load riders',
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

  const online = riders?.filter((r) => r.status === 'ONLINE').length ?? 0;

  return (
    <>
      <div className="page-head">
        <div>
          <h1>Riders</h1>
          <span className="subtitle">
            {riders
              ? `${online} online of ${riders.length} total`
              : 'fleet roster and live load'}
          </span>
        </div>
        <button type="button" onClick={() => setTick((n) => n + 1)}>
          Refresh
        </button>
      </div>

      <Panel title="Fleet">
        {riders === null && !error && <LoadingState label="Loading riders…" />}
        {error && riders === null && (
          <ErrorState message={error} onRetry={() => setTick((n) => n + 1)} />
        )}
        {error && riders !== null && (
          <div className="panel-head" style={{ color: 'var(--bad)' }}>
            refresh failed: {error} — showing last loaded data
          </div>
        )}
        {riders !== null && riders.length === 0 && (
          <EmptyState message="No riders provisioned" />
        )}
        {riders !== null && riders.length > 0 && (
          <table>
            <thead>
              <tr>
                <th>Rider</th>
                <th>Name</th>
                <th>Status</th>
                <th>Load</th>
                <th>Capacity</th>
                <th>Last position</th>
              </tr>
            </thead>
            <tbody>
              {riders.map((rider) => (
                <tr key={rider.id}>
                  <td className="num">{shortId(rider.id)}</td>
                  <td>{rider.name}</td>
                  <td>
                    <StatusBadge status={rider.status} />
                  </td>
                  <td className="num">{rider.activeLoad}</td>
                  <td className="num">{rider.capacity}</td>
                  <td className="num">
                    {rider.lastLat !== null && rider.lastLng !== null
                      ? `${rider.lastLat.toFixed(5)}, ${rider.lastLng.toFixed(5)}`
                      : '—'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Panel>
    </>
  );
}
