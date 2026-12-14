import { useState, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { AlertTriangle } from 'lucide-react';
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
import { adminErrorMessage } from '@/utils/adminError';

interface AdminDeleteUserDialogProps {
  open: boolean;
  email: string;
  /** Both are recoverable changes; permanent deletion is not offered while it is paused. */
  mode: 'delete' | 'restore';
  onOpenChange: (open: boolean) => void;
  onConfirm: (password: string) => Promise<void>;
}

/** High-risk confirmation: the administrator re-enters their own password before a delete or restore. */
export function AdminDeleteUserDialog({ open, email, mode, onOpenChange, onConfirm }: AdminDeleteUserDialogProps) {
  const { t } = useTranslation();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');

  const close = (next: boolean) => {
    if (!next) {
      setPassword('');
      setFailure('');
    }
    onOpenChange(next);
  };

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!password || busy) return;
    setBusy(true);
    setFailure('');
    try {
      await onConfirm(password);
      close(false);
    } catch (error) {
      setFailure(adminErrorMessage(error, t, t('admin.users.deleteDialog.failed')));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent>
        <form onSubmit={submit} className="space-y-4">
          <DialogHeader>
            <DialogTitle className="flex items-center text-red-600">
              <AlertTriangle className="w-5 h-5 mr-2" />
              {t(`admin.users.${mode}Dialog.title`)}
            </DialogTitle>
            <DialogDescription className="text-red-600 font-medium">
              {t(`admin.users.${mode}Dialog.warning`, { email })}
            </DialogDescription>
          </DialogHeader>
          <p className="text-sm">{t('admin.users.deleteDialog.passwordPrompt')}</p>
          <Input
            type="password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            autoComplete="current-password"
            aria-label={t('admin.users.deleteDialog.passwordLabel')}
          />
          {failure && <p role="alert" className="text-sm text-red-600">{failure}</p>}
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => close(false)}>{t('common.cancel')}</Button>
            <Button type="submit" variant="destructive" disabled={!password || busy}>
              {t(`admin.users.${mode}Dialog.confirm`)}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
