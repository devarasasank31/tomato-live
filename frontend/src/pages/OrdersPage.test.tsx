import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Order } from '../api/types';
import { OrdersPage } from './OrdersPage';

function order(overrides: Partial<Order> = {}): Order {
  return {
    id: '3044d4a1-0000-4000-8000-000000000000',
    status: 'PLACED',
    total: 23000,
    currency: 'USD',
    subtotal: 20000,
    deliveryFee: 3000,
    paymentStatus: 'PAID',
    restaurantId: 'r-1',
    restaurantName: 'Track Kitchen',
    destinationAddress: '7 North Road',
    destinationLat: 12.97,
    destinationLng: 77.59,
    items: [],
    etaSeconds: 780,
    etaDistanceMeters: 2140,
    assignedRiderId: null,
    cancelReason: null,
    placedAt: '2026-01-05T14:03:25Z',
    acceptedAt: null,
    readyAt: null,
    pickedUpAt: null,
    deliveredAt: null,
    cancelledAt: null,
    events: [],
    ...overrides,
  };
}

function renderBoard() {
  return render(
    <MemoryRouter
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <OrdersPage />
    </MemoryRouter>,
  );
}

function respondWith(body: unknown) {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue({
      ok: true,
      status: 200,
      text: async () => JSON.stringify(body),
    }),
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('OrdersPage', () => {
  it('shows an explicit loading state before the first response', async () => {
    respondWith([]);
    renderBoard();
    expect(screen.getByRole('status')).toHaveTextContent('Loading orders…');
    await screen.findByText('No orders yet');
  });

  it('renders real order rows once data arrives', async () => {
    respondWith([order()]);
    renderBoard();
    await screen.findByText('Track Kitchen');
    expect(screen.getByText('3044d4a1')).toBeInTheDocument();
    expect(screen.getByText('PLACED')).toBeInTheDocument();
    expect(screen.getByText('$230.00')).toBeInTheDocument();
    expect(screen.getByText('13 min')).toBeInTheDocument();
  });

  it('renders the empty state when the API returns no orders', async () => {
    respondWith([]);
    renderBoard();
    expect(await screen.findByText('No orders yet')).toBeInTheDocument();
  });

  it('surfaces an error with a retry action when the API fails', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockRejectedValue(new TypeError('Failed to fetch')),
    );
    renderBoard();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Failed to fetch');
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it('keeps last data visible and labels it when a refresh fails', async () => {
    let call = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(() => {
        call += 1;
        if (call === 1) {
          return Promise.resolve({
            ok: true,
            status: 200,
            text: async () => JSON.stringify([order()]),
          });
        }
        return Promise.reject(new TypeError('Failed to fetch'));
      }),
    );
    const { container } = renderBoard();
    await screen.findByText('Track Kitchen');
    // Force an immediate refresh; the interval poll would take 5 s.
    const refresh = screen.getByRole('button', { name: 'Refresh' });
    fireEvent.click(refresh);
    await waitFor(() => {
      expect(container.textContent).toContain('refresh failed');
    });
    // The stale row is still on screen, explicitly marked.
    expect(screen.getByText('Track Kitchen')).toBeInTheDocument();
  });
});
