import { describe, it, expect, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import AdminLogin from './AdminLogin';

const loginAdmin = vi.fn().mockResolvedValue(undefined);
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: null, isAuthenticated: false, loginAdmin }),
}));
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));
vi.mock('@/components/SliderCaptcha', () => ({
  default: ({ onVerified }: { onVerified: (token: string) => void }) => (
    <button type="button" onClick={() => onVerified('captcha-token')}>solve</button>
  ),
}));

describe('AdminLogin', () => {
  it('offers email and password only, with no Google or sign-up option', () => {
    render(<MemoryRouter><AdminLogin /></MemoryRouter>);
    expect(screen.getByLabelText('auth.login.emailLabel')).toBeTruthy();
    expect(screen.getByLabelText('auth.login.passwordLabel')).toBeTruthy();
    expect(screen.queryByText(/google/i)).toBeNull();
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('signs in through the admin portal login', async () => {
    render(<MemoryRouter><AdminLogin /></MemoryRouter>);
    fireEvent.change(screen.getByLabelText('auth.login.emailLabel'), { target: { value: 'root@example.com' } });
    fireEvent.change(screen.getByLabelText('auth.login.passwordLabel'), { target: { value: 'pw' } });
    fireEvent.click(screen.getByText('solve'));
    fireEvent.click(screen.getByRole('button', { name: 'auth.adminLogin.submit' }));
    await waitFor(() => expect(loginAdmin).toHaveBeenCalledWith(
      { email: 'root@example.com', password: 'pw', captchaToken: 'captcha-token' }));
  });
});
