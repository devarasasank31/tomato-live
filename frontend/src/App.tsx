import { NavLink, Navigate, Route, Routes, useLocation } from 'react-router-dom';
import type { ReactNode } from 'react';
import { useAuth } from './auth/AuthContext';
import { DispatchPage } from './pages/DispatchPage';
import { LoginPage } from './pages/LoginPage';
import { OrderDetailPage } from './pages/OrderDetailPage';
import { OrdersPage } from './pages/OrdersPage';
import { RidersPage } from './pages/RidersPage';

function RequireAuth({ children }: { children: ReactNode }) {
  const { token } = useAuth();
  const location = useLocation();
  if (!token) {
    return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  }
  return <>{children}</>;
}

function RequireAdmin({ children }: { children: ReactNode }) {
  const { user } = useAuth();
  if (user?.role !== 'ADMIN') {
    return (
      <div className="panel">
        <div className="state error" role="alert">
          Admin role required — this view is restricted to operators with the
          ADMIN claim on their token.
        </div>
      </div>
    );
  }
  return <>{children}</>;
}

function TopBar() {
  const { token, user, logout } = useAuth();
  if (!token) {
    return null;
  }
  return (
    <header className="topbar">
      <span className="brand">
        Tomato <em>Live</em>
      </span>
      <nav className="nav">
        <NavLink to="/" end>
          Orders
        </NavLink>
        {user?.role === 'ADMIN' && (
          <>
            <NavLink to="/riders">Riders</NavLink>
            <NavLink to="/dispatch">Dispatch</NavLink>
          </>
        )}
      </nav>
      <span className="whoami">
        {user?.displayName} · {user?.role?.toLowerCase()}
        <button type="button" onClick={logout}>
          Sign out
        </button>
      </span>
    </header>
  );
}

export default function App() {
  const { token } = useAuth();
  return (
    <>
      <TopBar />
      <main className="main">
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route
            path="/"
            element={
              <RequireAuth>
                <OrdersPage />
              </RequireAuth>
            }
          />
          <Route
            path="/orders/:id"
            element={
              <RequireAuth>
                <OrderDetailPage />
              </RequireAuth>
            }
          />
          <Route
            path="/riders"
            element={
              <RequireAuth>
                <RequireAdmin>
                  <RidersPage />
                </RequireAdmin>
              </RequireAuth>
            }
          />
          <Route
            path="/dispatch"
            element={
              <RequireAuth>
                <RequireAdmin>
                  <DispatchPage />
                </RequireAdmin>
              </RequireAuth>
            }
          />
          <Route
            path="*"
            element={<Navigate to={token ? '/' : '/login'} replace />}
          />
        </Routes>
      </main>
    </>
  );
}
