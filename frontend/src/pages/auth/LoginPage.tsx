import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Mail, Lock, ArrowRight } from 'lucide-react';
import { authApi } from '../../api/auth';
import { AuthBrandPanel } from './AuthBrandPanel';
import { BrandLogo } from '../../components/shared/BrandLogo';
import { useAuthStore } from '../../store/authStore';

export function LoginPage() {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const login = useAuthStore(s => s.login);
  const navigate = useNavigate();

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError('');
    setLoading(true);
    try {
      const { data } = await authApi.login(email, password);
      login(data);
      navigate('/');
    } catch (err: any) {
      setError(err.response?.data?.message ?? 'Login failed');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="min-h-screen app-canvas flex">
      <AuthBrandPanel headline="Welcome back. Your portfolio, statements and spend in one reconciled view.">
        Nothing here is guessed: every figure traces back to a source document or is flagged for your review.
      </AuthBrandPanel>

      <div className="auth-texture flex-1 flex items-center justify-center p-4">
        <div className="w-full max-w-md">
          <div className="flex lg:hidden items-center justify-center mb-8">
            <BrandLogo markSize={44} />
          </div>

          <div className="card-elevated">
            <h1 className="text-xl font-semibold text-ink mb-1">Sign in</h1>
            <p className="text-sm text-gray-500 mb-6">Welcome back — enter your details to continue.</p>

            {error && (
              <div className="bg-bear/10 border border-bear/30 text-bear text-sm px-4 py-3 rounded-lg mb-4">
                {error}
              </div>
            )}

            <form onSubmit={submit} className="space-y-4">
              <div>
                <label htmlFor="auth-email" className="stat-label block mb-1.5">Email</label>
                <div className="relative">
                  <Mail size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-gray-500 pointer-events-none" aria-hidden />
                  <input id="auth-email" autoComplete="email"
                    type="email"
                    value={email}
                    onChange={e => setEmail(e.target.value)}
                    required
                    className="w-full bg-surface-hover border border-surface-border rounded-lg pl-10 pr-4 py-2.5 text-sm text-gray-200 outline-none focus:border-brand/50 transition-colors"
                    placeholder="you@example.com"
                  />
                </div>
              </div>
              <div>
                <label htmlFor="auth-password" className="stat-label block mb-1.5">Password</label>
                <div className="relative">
                  <Lock size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-gray-500 pointer-events-none" aria-hidden />
                  <input id="auth-password" autoComplete="current-password"
                    type="password"
                    value={password}
                    onChange={e => setPassword(e.target.value)}
                    required
                    className="w-full bg-surface-hover border border-surface-border rounded-lg pl-10 pr-4 py-2.5 text-sm text-gray-200 outline-none focus:border-brand/50 transition-colors"
                    placeholder="••••••••"
                  />
                </div>
              </div>
              <button type="submit" disabled={loading} className="btn-primary w-full py-2.5 disabled:opacity-50">
                {loading ? 'Signing in…' : <>Sign in <ArrowRight size={16} aria-hidden /></>}
              </button>
            </form>

            <p className="mt-4 text-center text-sm text-gray-500">
              Don't have an account?{' '}
              <Link to="/register" className="text-brand hover:text-brand-light">Register</Link>
            </p>
          </div>
          <p className="mt-4 text-center text-xs">
            <Link to="/admin/login" className="text-gray-600 hover:text-gray-400">Admin sign in</Link>
          </p>
        </div>
      </div>
    </div>
  );
}
