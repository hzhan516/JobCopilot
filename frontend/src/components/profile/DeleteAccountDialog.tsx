import { useCallback, useState, type ClipboardEvent, type DragEvent, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { AlertTriangle, Loader2 } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';

// Input types a browser reports when text arrives by anything other than typing.
const NON_TYPED_INPUT_TYPES = new Set(['insertFromPaste', 'insertFromDrop', 'insertFromYank', 'insertFromPasteAsQuotation']);

interface DeleteAccountDialogProps {
  open: boolean;
  email: string;
  onOpenChange: (open: boolean) => void;
  onConfirm: (typedEmail: string) => Promise<void>;
}

/**
 * Asks the user to type their own email before a permanent deletion. Pasting and dropping are blocked on purpose
 * so the confirmation cannot be satisfied without deliberately typing the address.
 */
export function DeleteAccountDialog({ open, email, onOpenChange, onConfirm }: DeleteAccountDialogProps) {
  const { t } = useTranslation();
  const [typed, setTyped] = useState('');
  const [busy, setBusy] = useState(false);
  const matches = typed.trim().toLowerCase() === email.trim().toLowerCase() && email.trim() !== '';

  // React's onBeforeInput is not the native event, so the native listener is attached directly.
  const blockNonTypedInput = useCallback((node: HTMLInputElement | null) => {
    node?.addEventListener('beforeinput', (event) => {
      if (NON_TYPED_INPUT_TYPES.has((event as InputEvent).inputType)) event.preventDefault();
    });
  }, []);

  const block = (event: ClipboardEvent<HTMLInputElement> | DragEvent<HTMLInputElement>) => event.preventDefault();

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!matches || busy) return;
    setBusy(true);
    try {
      await onConfirm(typed.trim());
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) setTyped('');
        onOpenChange(next);
      }}
    >
      <DialogContent>
        <form onSubmit={submit} className="space-y-4">
          <DialogHeader>
            <DialogTitle className="flex items-center text-red-600">
              <AlertTriangle className="w-5 h-5 mr-2" />
              {t('profile.deleteAccount.title')}
            </DialogTitle>
            <DialogDescription className="text-red-600 font-medium">
              {t('profile.deleteAccount.warning')}
            </DialogDescription>
          </DialogHeader>
          <p className="text-sm">{t('profile.deleteAccount.instruction', { email })}</p>
          <Input
            value={typed}
            onChange={(event) => setTyped(event.target.value)}
            onPaste={block}
            onDrop={block}
            ref={blockNonTypedInput}
            autoComplete="off"
            autoCorrect="off"
            spellCheck={false}
            aria-label={t('profile.deleteAccount.inputLabel')}
          />
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
              {t('common.cancel')}
            </Button>
            <Button type="submit" variant="destructive" disabled={!matches || busy}>
              {busy && <Loader2 className="w-4 h-4 mr-2 animate-spin" />}
              {t('profile.deleteAccount.confirm')}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
