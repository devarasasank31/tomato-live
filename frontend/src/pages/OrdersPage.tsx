import * as Select from '@radix-ui/react-select';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { apiFetch } from '../api/client';
import type { Order, OrderStatus } from '../api/types';
import { EmptyState, ErrorState, LoadingState, StatusBadge } from '../components/states';
import { formatEta, formatMoney, formatTime, shortId } from '../format';

const STATUSES: OrderStatus[] = [
  'PLACED',
  'ACCEPTED',
  'READY',
  'PICKED_UP',
  'DELIVERED',
  'CANCELLED',
];

const POLL_MS = 5000;

/**
 * Live orders board: the operator's home screen. Polls every 5 s, keeps the
 * last good data visible when a refresh fails, and states exactly which
 * condition the table is in (loading / error / empty / data).
 */
export function OrdersPage() {
  const [orders, setOrders] = useState<Order[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [status, setStatus] = useState<string>('ALL');
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [tick, setTick] = useState(0);
  const mounted = useRef(true);
  const requestSeq = useRef(0);

  const load = useCallback(async () => {
    const seq = ++requestSeq.current;
    try {
      const query = status === 'ALL' ? '' : `?status=${status}`;
      const data = await apiFetch<Order[]>(`/api/orders${query}`);
      if (mounted.current && seq === requestSeq.current) {
        setOrders(data);
        setError(null);
        setUpdatedAt(new Date());
      }
    } catch (loadError) {
      if (mounted.current && seq === requestSeq.current) {
        setError(
          loadError instanceof Error ? loadError.message : 'Failed to load orders',
        );
      }
    }
  }, [status]);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  // Changing the filter invalidates what is on screen; a refresh tick does not
  // — stale-but-labelled data beats a flashing empty table.
  useEffect(() => {
    requestSeq.current += 1;
    setOrders(null);
    setError(null);
  }, [status]);

  useEffect(() => {
    void load();
    const timer = setInterval(() => {
      if (!document.hidden) {
        void load();
      }
    }, POLL_MS);
    return () => clearInterval(timer);
  }, [load, tick]);

  return (
    <>
      <div className="page-head">
        <div>
          <h1>Live orders</h1>
          <span className="subtitle">
            {updatedAt
              ? `updated ${updatedAt.toLocaleTimeString('en-GB', { hour12: false })}`
              : 'not yet loaded'}
          </span>
        </div>
        <div className="filters">
          <Select.Root value={status} onValueChange={setStatus}>
            <Select.Trigger className="select-trigger" aria-label="Filter by status">
              <Select.Value />
              <Select.Icon>▾</Select.Icon>
            </Select.Trigger>
            <Select.Portal>
              <Select.Content className="select-content" position="popper">
                <Select.Viewport>
                  <Select.Item className="select-item" value="ALL">
                    All statuses
                  </Select.Item>
                  {STATUSES.map((s) => (
                    <Select.Item key={s} className="select-item" value={s}>
                      {s.replace('_', ' ')}
                    </Select.Item>
                  ))}
                </Select.Viewport>
              </Select.Content>
            </Select.Portal>
          </Select.Root>
          <button type="button" onClick={() => setTick((n) => n + 1)}>
            Refresh
          </button>
        </div>
      </div>

      <div className="panel">
        {orders === null && !error && <LoadingState label="Loading orders…" />}
        {error && orders === null && (
          <ErrorState message={error} onRetry={() => setTick((n) => n + 1)} />
        )}
        {error && orders !== null && (
          <div className="panel-head" style={{ color: 'var(--bad)' }}>
            refresh failed: {error} — showing last loaded data
          </div>
        )}
        {orders !== null && orders.length === 0 && (
          <EmptyState
            message={
              status === 'ALL' ? 'No orders yet' : `No ${status.toLowerCase()} orders`
            }
          />
        )}
        {orders !== null && orders.length > 0 && (
          <table>
            <thead>
              <tr>
                <th>Order</th>
                <th>Restaurant</th>
                <th>Status</th>
                <th>Payment</th>
                <th style={{ textAlign: 'right' }}>Total</th>
                <th>ETA</th>
                <th>Placed</th>
                <th>Rider</th>
              </tr>
            </thead>
            <tbody>
              {orders.map((order) => (
                <tr key={order.id} className="clickable">
                  <td className="num">
                    <Link to={`/orders/${order.id}`}>{shortId(order.id)}</Link>
                  </td>
                  <td>{order.restaurantName}</td>
                  <td>
                    <StatusBadge status={order.status} />
                  </td>
                  <td>
                    <StatusBadge status={order.paymentStatus} />
                  </td>
                  <td className="num" style={{ textAlign: 'right' }}>
                    {formatMoney(order.total, order.currency)}
                  </td>
                  <td className="num">{formatEta(order.etaSeconds)}</td>
                  <td className="num">{formatTime(order.placedAt)}</td>
                  <td className="num">
                    {order.assignedRiderId ? shortId(order.assignedRiderId) : '—'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </>
  );
}
