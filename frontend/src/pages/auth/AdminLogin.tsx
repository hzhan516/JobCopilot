import { useState, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { Navigate, useNavigate } from 'react-router-dom';
import { Loader2 } from 'lucide-react';
import { useAuth } from '@/hooks/useAuth';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Alert, AlertDescription } from '@/components/ui/alert';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import SliderCaptcha from '@/components/SliderCaptcha';

/** Sign-in for administrators. Email and password only: there is deliberately no Google or sign-up option. */
export default function AdminLogin() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { user, isAuthenticated, loginAdmin } = useAuth();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [captchaToken, setCaptchaToken] = useState('');
  const [captchaKey, setCaptchaKey] = useState(0);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  if (isAuthenticated && user?.role === 'ADMIN') {
    return <Navigate to="/admin" replace />;
  }

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!captchaToken) {
      setError(t('auth.captcha.required'));
      return;
    }
    setBusy(true);
    setError('');
    try {
      await loginAdmin({ email, password, captchaToken });
      navigate('/admin', { replace: true });
    } catch {
      setError(t('auth.login.errorInvalidCredentials'));
      setCaptchaToken('');
      setCaptchaKey((key) => key + 1);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="min-h-screen flex items-center justify-center bg-gray-100 px-4">
      <Card className="w-full max-w-md shadow-xl">
        <CardHeader>
          <CardTitle className="text-2xl text-center">{t('auth.adminLogin.title')}</CardTitle>
        </CardHeader>
        <CardContent>
          {error && (
            <Alert variant="destructive" className="mb-4">
              <AlertDescription>{error}</AlertDescription>
            </Alert>
          )}
          <form onSubmit={submit} className="space-y-4">
            <Input
              type="email"
              value={email}
              onChange={(event) => setEmail(event.target.value)}
              placeholder={t('auth.login.emailPlaceholder')}
              aria-label={t('auth.login.emailLabel')}
              autoComplete="username"
              required
            />
            <Input
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              placeholder={t('auth.login.passwordPlaceholder')}
              aria-label={t('auth.login.passwordLabel')}
              autoComplete="current-password"
              required
            />
            <SliderCaptcha
              key={captchaKey}
              onVerified={setCaptchaToken}
              onError={() => setError(t('auth.captcha.required'))}
              className="mx-auto"
            />
            <Button type="submit" className="w-full" disabled={busy || !email || !password}>
              {busy && <Loader2 className="w-4 h-4 mr-2 animate-spin" />}
              {t('auth.adminLogin.submit')}
            </Button>
          </form>
        </CardContent>
      </Card>
    </div>
  );
}
