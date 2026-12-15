import { describe, it, expect, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { DeleteAccountDialog } from './DeleteAccountDialog';

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

const EMAIL = 'me@example.com';

function setup(onConfirm = vi.fn().mockResolvedValue(undefined)) {
  render(<DeleteAccountDialog open email={EMAIL} onOpenChange={() => {}} onConfirm={onConfirm} />);
  return { onConfirm, input: screen.getByRole('textbox'), button: screen.getByRole('button', { name: 'profile.deleteAccount.confirm' }) };
}

describe('DeleteAccountDialog', () => {
  it('warns that deletion is irreversible and removes all data', () => {
    setup();
    expect(screen.getByText('profile.deleteAccount.warning')).toBeTruthy();
  });

  it('keeps the confirm button disabled until the typed email matches', () => {
    const { input, button } = setup();
    expect((button as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(input, { target: { value: 'wrong@example.com' } });
    expect((button as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(input, { target: { value: EMAIL } });
    expect((button as HTMLButtonElement).disabled).toBe(false);
  });

  it('refuses pasted and dropped text', () => {
    const { input } = setup();
    const paste = new Event('paste', { bubbles: true, cancelable: true });
    expect(input.dispatchEvent(paste)).toBe(false);
    const drop = new Event('drop', { bubbles: true, cancelable: true });
    expect(input.dispatchEvent(drop)).toBe(false);
  });

  it('refuses input events that come from pasting', () => {
    const { input } = setup();
    const event = new InputEvent('beforeinput', { inputType: 'insertFromPaste', bubbles: true, cancelable: true });
    expect(input.dispatchEvent(event)).toBe(false);
  });

  it('sends the typed email when confirmed', async () => {
    const { onConfirm, input, button } = setup();
    fireEvent.change(input, { target: { value: EMAIL } });
    fireEvent.click(button);
    await waitFor(() => expect(onConfirm).toHaveBeenCalledWith(EMAIL));
  });
});
