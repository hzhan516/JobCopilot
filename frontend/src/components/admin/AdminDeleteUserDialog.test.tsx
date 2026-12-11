import { describe, it, expect, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { AdminDeleteUserDialog } from './AdminDeleteUserDialog';

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));

function setup(permanent: boolean, onConfirm = vi.fn().mockResolvedValue(undefined)) {
  render(<AdminDeleteUserDialog open email="a@b.test" permanent={permanent} onOpenChange={() => {}} onConfirm={onConfirm} />);
  const confirmName = permanent ? 'admin.users.deleteDialog.confirmPermanent' : 'admin.users.deleteDialog.confirm';
  return { onConfirm, input: screen.getByLabelText('admin.users.deleteDialog.passwordLabel'), button: screen.getByRole('button', { name: confirmName }) as HTMLButtonElement };
}

describe('AdminDeleteUserDialog', () => {
  it('shows the high-risk warning for the first delete', () => {
    setup(false);
    expect(screen.getByText('admin.users.deleteDialog.warning')).toBeTruthy();
  });

  it('shows the permanent-removal warning for a deleted account', () => {
    setup(true);
    expect(screen.getByText('admin.users.deleteDialog.permanentWarning')).toBeTruthy();
  });

  it('needs a password before it can be confirmed, and sends it', async () => {
    const { onConfirm, input, button } = setup(false);
    expect(button.disabled).toBe(true);
    fireEvent.change(input, { target: { value: 'secret-pass' } });
    expect(button.disabled).toBe(false);
    fireEvent.click(button);
    await waitFor(() => expect(onConfirm).toHaveBeenCalledWith('secret-pass'));
  });

  it('reports a refused confirmation', async () => {
    const { input, button } = setup(false, vi.fn().mockRejectedValue(new Error('bad password')));
    fireEvent.change(input, { target: { value: 'nope' } });
    fireEvent.click(button);
    expect(await screen.findByRole('alert')).toBeTruthy();
  });
});
