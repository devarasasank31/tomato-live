import { useCallback, useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { apiFetch } from '../api/client';
import type {
  AssignedEvent,
  Order,
  RiderPositionEvent,
  StatusEvent,
} from '../api/types';
import { EmptyState, ErrorState, LoadingState, Panel, StatusBadge } from '../components/states';
import {
  formatDistance,
  formatEta,
  formatMoney,
  formatTime,
  shortId,
} from '../format';
import { type SseEvent } from '../sse/parser';
import { useSse } from '../sse/useSse';

interface LiveLine {
  at: string;
  text: string;
}

/**
 * Order detail: one SSE subscription drives the status, ETA and rider
 * position; the server-rendered timeline below it is the audit trail. Both
 * sources are shown — the live feed never rewrites history.
 */
export function OrderDetailPage() {
  const { id = '' } = useParams();
  const [order, setOrder] = useState<Order | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [liveLines, setLiveLines] = useState<LiveLine[]>([]);
  const [riderPos, setRiderPos] = useState<RiderPositionEvent | null>(null);

  const load = useCallback(async () => {
    try {
      const data = await apiFetch<Order>(`/api/orders/${id}`);
      setOrder(data);
      setLoadError(null);
    } catch (loadError_) {
      setLoadError(
        loadError_ instanceof Error ? loadError_.message : 'Failed to load order',
      );
    }
  }, [id]);

  useEffect(() => {
    void load();
  }, [load]);

  const onEvent = useCallback(
    (event: SseEvent) => {
      if (event.data.length === 0) {
        return;
      }
      let payload: unknown;
      try {
        payload = JSON.parse(event.data);
      } catch {
        return; // Never render a frame we cannot read.
      }
      if (event.event === 'snapshot') {
        setOrder(payload as Order);
        setLiveLines((lines) =>
          [{ at: new Date().toISOString(), text: 'subscribed — snapshot received' }, ...lines].slice(0, 50),
        );
        return;
      }
      if (event.event === 'status') {
        const status = payload as StatusEvent;
        setOrder((prev) =>
          prev
            ? {
                ...prev,
                status: status.status,
                assignedRiderId: status.assignedRiderId,
                etaSeconds: status.etaSeconds,
                etaDistanceMeters: status.etaDistanceMeters,
              }
            : prev,
        );
        setLiveLines((lines) =>
          [
            {
              at: status.at,
              text: `status → ${status.status.replace('_', ' ')} (ETA ${
                status.etaSeconds === null ? '—' : formatEta(status.etaSeconds)
              })`,
            },
            ...lines,
          ].slice(0, 50),
        );
        return;
      }
      if (event.event === 'assigned') {
        const assigned = payload as AssignedEvent;
        setOrder((prev) =>
          prev
            ? {
                ...prev,
                assignedRiderId: assigned.riderId,
                etaSeconds: assigned.etaSeconds,
                etaDistanceMeters: assigned.etaDistanceMeters,
              }
            : prev,
        );
        setLiveLines((lines) =>
          [
            {
              at: assigned.at,
              text: `rider ${shortId(assigned.riderId)} assigned`,
            },
            ...lines,
          ].slice(0, 50),
        );
        return;
      }
      if (event.event === 'rider') {
        const moved = payload as RiderPositionEvent;
        setRiderPos(moved);
        setOrder((prev) =>
          prev
            ? {
                ...prev,
                etaSeconds: moved.etaSeconds,
                etaDistanceMeters: moved.etaDistanceMeters,
              }
            : prev,
        );
        setLiveLines((lines) =>
          [
            {
              at: moved.at,
              text: `rider ${shortId(moved.riderId)} at ${moved.lat.toFixed(5)}, ${moved.lng.toFixed(
                5,
              )} — ${moved.phase.replace('_', ' ')}`,
            },
            ...lines,
          ].slice(0, 50),
        );
      }
    },
    [],
  );

  const stream = useSse(`/api/orders/${id}/track`, onEvent, id.length > 0);

  if (loadError) {
    return <ErrorState message={loadError} onRetry={() => void load()} />;
  }
  if (!order) {
    return <LoadingState label="Loading order…" />;
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h1>
            Order <span className="num">{shortId(order.id)}</span>
          </h1>
          <span className="subtitle">
            {order.restaurantName} → {order.destinationAddress}
          </span>
        </div>
        <div className="toolbar">
          <span className={`stream-state ${stream.state}`}>
            {stream.state === 'open'
              ? '● live'
              : stream.state === 'connecting'
                ? 'connecting…'
                : 'stream offline'}
          </span>
          {stream.state === 'error' && (
            <button type="button" onClick={stream.retry}>
              Reconnect
            </button>
          )}
        </div>
      </div>

      {stream.state === 'error' && (
        <div className="form-error" role="alert" style={{ marginBottom: 12 }}>
          Live stream: {stream.error ?? 'failed'} — ETA below may be stale.
        </div>
      )}

      <div className="detail-grid">
        <div style={{ display: 'grid', gap: 14, alignContent: 'start' }}>
          <Panel title="Status">
            <div className="panel-body">
              <div className="eta-line">
                <StatusBadge status={order.status} />
                <span className="eta-value">{formatEta(order.etaSeconds)}</span>
                <span className="subtitle">
                  {formatDistance(order.etaDistanceMeters)} remaining
                </span>
                <span className="subtitle">
                  payment: <StatusBadge status={order.paymentStatus} />
                </span>
              </div>
              {riderPos && (
                <p className="subtitle" style={{ marginBottom: 0 }}>
                  rider last reported {formatTime(riderPos.at)} at{' '}
                  <span className="num">
                    {riderPos.lat.toFixed(5)}, {riderPos.lng.toFixed(5)}
                  </span>{' '}
                  ({riderPos.phase.replace('_', ' ')})
                </p>
              )}
            </div>
          </Panel>

          <Panel title="Items">
            <table>
              <thead>
                <tr>
                  <th>Item</th>
                  <th style={{ textAlign: 'right' }}>Qty</th>
                  <th style={{ textAlign: 'right' }}>Unit</th>
                  <th style={{ textAlign: 'right' }}>Line</th>
                </tr>
              </thead>
              <tbody>
                {order.items.map((item) => (
                  <tr key={item.name}>
                    <td>{item.name}</td>
                    <td className="num" style={{ textAlign: 'right' }}>
                      {item.quantity}
                    </td>
                    <td className="num" style={{ textAlign: 'right' }}>
                      {formatMoney(item.unitPrice, order.currency)}
                    </td>
                    <td className="num" style={{ textAlign: 'right' }}>
                      {formatMoney(item.lineTotal, order.currency)}
                    </td>
                  </tr>
                ))}
                <tr>
                  <td className="muted">Subtotal</td>
                  <td />
                  <td />
                  <td className="num" style={{ textAlign: 'right' }}>
                    {formatMoney(order.subtotal, order.currency)}
                  </td>
                </tr>
                <tr>
                  <td className="muted">Delivery fee</td>
                  <td />
                  <td />
                  <td className="num" style={{ textAlign: 'right' }}>
                    {formatMoney(order.deliveryFee, order.currency)}
                  </td>
                </tr>
                <tr>
                  <td>
                    <strong>Total</strong>
                  </td>
                  <td />
                  <td />
                  <td className="num" style={{ textAlign: 'right' }}>
                    <strong>{formatMoney(order.total, order.currency)}</strong>
                  </td>
                </tr>
              </tbody>
            </table>
          </Panel>

          <Panel title="Timeline (server record)">
            {order.events.length === 0 ? (
              <EmptyState message="No events recorded yet" />
            ) : (
              <table>
                <tbody>
                  {order.events.map((event, index) => (
                    <tr key={`${event.type}-${index}`}>
                      <td className="num" style={{ width: 90 }}>
                        {formatTime(event.occurredAt)}
                      </td>
                      <td style={{ width: 130 }}>
                        <span className="muted">{event.actorRole.toLowerCase()}</span>
                      </td>
                      <td>{event.message}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </Panel>
        </div>

        <div style={{ display: 'grid', gap: 14, alignContent: 'start' }}>
          <Panel
            title="Live stream"
            actions={
              <span className={`stream-state ${stream.state}`}>
                {stream.state === 'open'
                  ? 'connected'
                  : stream.state === 'connecting'
                    ? 'connecting'
                    : 'offline'}
              </span>
            }
          >
            {liveLines.length === 0 ? (
              <EmptyState message="Waiting for the first event…" />
            ) : (
              <ul className="live-feed panel-body">
                {liveLines.map((line, index) => (
                  <li key={`${line.at}-${index}`}>
                    <time>{formatTime(line.at)}</time>
                    <span>{line.text}</span>
                  </li>
                ))}
              </ul>
            )}
          </Panel>

          <Panel title="Delivery">
            <dl className="kv panel-body">
              <dt>Order id</dt>
              <dd>{order.id}</dd>
              <dt>Placed</dt>
              <dd>{formatTime(order.placedAt)}</dd>
              <dt>Accepted</dt>
              <dd>{formatTime(order.acceptedAt)}</dd>
              <dt>Ready</dt>
              <dd>{formatTime(order.readyAt)}</dd>
              <dt>Picked up</dt>
              <dd>{formatTime(order.pickedUpAt)}</dd>
              <dt>Delivered</dt>
              <dd>{formatTime(order.deliveredAt)}</dd>
              {order.cancelledAt && (
                <>
                  <dt>Cancelled</dt>
                  <dd>{formatTime(order.cancelledAt)}</dd>
                </>
              )}
              <dt>Rider</dt>
              <dd>{order.assignedRiderId ? shortId(order.assignedRiderId) : '—'}</dd>
            </dl>
          </Panel>
        </div>
      </div>
    </>
  );
}
