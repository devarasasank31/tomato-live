import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider } from '../auth/AuthContext';
import { LoginPage } from './LoginPage';

function renderLogin() {
  return render(
    <MemoryRouter
      initialEntries={['/login']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <AuthProvider>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/" element={<div>orders board</div>} />
        </Routes>
      </AuthProvider>
    </MemoryRouter>,
  );
}

function respondWith(status: number, body: unknown) {
  const mock = vi.fn().mockResolvedValue({
    ok: status < 400,
    status,
    text: async () => JSON.stringify(body),
  });
  vi.stubGlobal('fetch', mock);
  return mock;
}

afterEach(() => {
  vi.unstubAllGlobals();
  localStorage.clear();
});

describe('LoginPage', () => {
  it('stores the session and lands on the board after a successful login', async () => {
    const mock = respondWith(200, {
      accessToken: 'tok-abc',
      tokenType: 'Bearer',
      expiresIn: 900,
      userId: 'u-1',
      role: 'ADMIN',
      displayName: 'Sam Operator',
    });
    const user = userEvent.setup();
    renderLogin();

    await user.type(screen.getByLabelText('Email'), 'ops@tomato.test');
    await user.type(screen.getByLabelText('Password'), 'correct-horse');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    await screen.findByText('orders board');
    expect(localStorage.getItem('tomato.token')).toBe('tok-abc');
    expect(localStorage.getItem('tomato.user')).toContain('ADMIN');

    const [url, init] = mock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/auth/login');
    expect(JSON.parse(init.body as string)).toEqual({
      email: 'ops@tomato.test',
      password: 'correct-horse',
    });
  });

  it('shows the backend error message and stays on the form when login fails', async () => {
    respondWith(401, {
      code: 'bad_credentials',
      message: 'Invalid email or password',
    });
    const user = userEvent.setup();
    renderLogin();

    await user.type(screen.getByLabelText('Email'), 'ops@tomato.test');
    await user.type(screen.getByLabelText('Password'), 'wrong');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Invalid email or password');
    expect(localStorage.getItem('tomato.token')).toBeNull();
    expect(screen.queryByText('orders board')).not.toBeInTheDocument();
  });

  it('renders a signed-in visitor straight to the board', async () => {
    localStorage.setItem('tomato.token', 'tok-existing');
    localStorage.setItem(
      'tomato.user',
      JSON.stringify({ userId: 'u-1', role: 'ADMIN', displayName: 'Sam' }),
    );
    renderLogin();
    expect(await screen.findByText('orders board')).toBeInTheDocument();
  });
});
