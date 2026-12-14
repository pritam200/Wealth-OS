import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { lazy, Suspense } from 'react';
import { ArrowLeft } from 'lucide-react';
import { LoginPage } from './pages/auth/LoginPage';
import { RegisterPage } from './pages/auth/RegisterPage';
import { AppShell } from './components/layout/AppShell';
import { PageSkeleton } from './components/shared/Skeleton';
import { ConfirmProvider } from './components/shared/Confirm';
import { useAuthStore } from './store/authStore';

// The app's tabs are code-split and registered in navigation/registry.tsx. Only the routes that
// live outside the shell are declared here.
const AdminConsolePage = lazy(() => import('./pages/AdminConsolePage').then(m => ({ default: m.AdminConsolePage })));
const AdminLoginPage   = lazy(() => import('./pages/auth/AdminLoginPage').then(m => ({ default: m.AdminLoginPage })));
const StockPage        = lazy(() => import('./pages/StockPage').then(m => ({ default: m.StockPage })));

function PrivateRoute({ children, to = '/login' }: { children: React.ReactNode; to?: string }) {
  const isAuthenticated = useAuthStore(s => s.isAuthenticated);
  return isAuthenticated ? <>{children}</> : <Navigate to={to} replace />;
}

export default function App() {
  return (
    <ConfirmProvider>
    <BrowserRouter>
      <Routes>
        <Route path="/login"    element={<LoginPage />} />
        <Route path="/register" element={<RegisterPage />} />
        <Route path="/admin/login" element={<Suspense fallback={null}><AdminLoginPage /></Suspense>} />
        <Route path="/admin" element={<PrivateRoute to="/admin/login"><Suspense fallback={null}><AdminConsolePage /></Suspense></PrivateRoute>} />
        <Route path="/stock/:symbol" element={
          <PrivateRoute>
            <div className="min-h-screen app-canvas p-4 md:p-6 max-w-screen-2xl mx-auto">
              <button onClick={() => window.history.back()}
                className="btn-secondary btn-sm mb-5">
                <ArrowLeft size={16} aria-hidden /> Back
              </button>
              <Suspense fallback={<PageSkeleton kpis={3} />}>
                <StockPage />
              </Suspense>
            </div>
          </PrivateRoute>
        } />
        <Route path="/*" element={<PrivateRoute><AppShell /></PrivateRoute>} />
      </Routes>
    </BrowserRouter>
    </ConfirmProvider>
  );
}
