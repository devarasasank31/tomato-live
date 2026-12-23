import type { ReactNode } from 'react';

/** Explicit loading / error / empty states — no page renders a blank region. */

export function LoadingState({ label = 'Loading…' }: { label?: string }) {
  return (
    <div className="state" role="status">
      {label}
    </div>
  );
}

export function ErrorState({
  message,
  onRetry,
}: {
  message: string;
  onRetry?: () => void;
}) {
  return (
    <div className="state error" role="alert">
      <div>{message}</div>
      {onRetry && (
        <button type="button" className="retry" onClick={onRetry}>
          Retry
        </button>
      )}
    </div>
  );
}

export function EmptyState({ message }: { message: string }) {
  return (
    <div className="state" role="status">
      {message}
    </div>
  );
}

export function StatusBadge({ status }: { status: string }) {
  const cssClass = status.toLowerCase().replace(/[^a-z_]/g, '') || 'default';
  return <span className={`badge ${cssClass}`}>{status.replace(/_/g, ' ')}</span>;
}

export function Panel({
  title,
  actions,
  children,
}: {
  title: string;
  actions?: ReactNode;
  children: ReactNode;
}) {
  return (
    <section className="panel">
      <div className="panel-head">
        <span>{title}</span>
        {actions}
      </div>
      {children}
    </section>
  );
}
