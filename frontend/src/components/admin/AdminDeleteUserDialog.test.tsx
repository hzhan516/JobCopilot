import { describe, it, expect, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { AdminDeleteUserDialog } from './AdminDeleteUserDialog';

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));

function setup(mode: 'delete' | 'restore', onConfirm = vi.fn().mockResolvedValue(undefined)) {
  render(<AdminDeleteUserDialog open email="a@b.test" mode={mode} onOpenChange={() => {}} onConfirm={onConfirm} />);
  return {
    onConfirm,
    input: screen.getByLabelText('admin.users.deleteDialog.passwordLabel'),
    button: screen.getByRole('button', { name: `admin.users.${mode}Dialog.confirm` }) as HTMLButtonElement,
  };
}

describe('AdminDeleteUserDialog', () => {
  it('explains that a delete is recoverable', () => {
    setup('delete');
    expect(screen.getByText('admin.users.deleteDialog.warning')).toBeTruthy();
  });

  it('explains that a restored account comes back suspended', () => {
    setup('restore');
    expect(screen.getByText('admin.users.restoreDialog.warning')).toBeTruthy();
  });

  it('needs a password before it can be confirmed, and sends it once for a double click', async () => {
    const { onConfirm, input, button } = setup('delete', vi.fn(() => new Promise<void>(() => {})));
    expect(button.disabled).toBe(true);
    fireEvent.change(input, { target: { value: 'secret-pass' } });
    fireEvent.click(button);
    fireEvent.click(button);
    await waitFor(() => expect(button.disabled).toBe(true));
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(onConfirm).toHaveBeenCalledWith('secret-pass');
  });

  it('reports a refused confirmation', async () => {
    const { input, button } = setup('delete', vi.fn().mockRejectedValue(new Error('bad password')));
    fireEvent.change(input, { target: { value: 'nope' } });
    fireEvent.click(button);
    expect((await screen.findByRole('alert')).textContent).toBe('admin.users.deleteDialog.failed');
  });
});
