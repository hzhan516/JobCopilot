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

interface AdminDeleteUserDialogProps {
  open: boolean;
  email: string;
  /** True when the account is already deleted, so confirming removes it and all of its data for good. */
  permanent: boolean;
  onOpenChange: (open: boolean) => void;
  onConfirm: (password: string) => Promise<void>;
}

/** High-risk confirmation: the administrator re-enters their own password before any delete. */
export function AdminDeleteUserDialog({ open, email, permanent, onOpenChange, onConfirm }: AdminDeleteUserDialogProps) {
  const { t } = useTranslation();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);

  const close = (next: boolean) => {
    if (!next) {
      setPassword('');
      setFailed(false);
    }
    onOpenChange(next);
  };

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (!password || busy) return;
    setBusy(true);
    setFailed(false);
    try {
      await onConfirm(password);
      close(false);
    } catch {
      setFailed(true);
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
              {t(permanent ? 'admin.users.deleteDialog.permanentTitle' : 'admin.users.deleteDialog.title')}
            </DialogTitle>
            <DialogDescription className="text-red-600 font-medium">
              {t(permanent ? 'admin.users.deleteDialog.permanentWarning' : 'admin.users.deleteDialog.warning', { email })}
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
          {failed && <p role="alert" className="text-sm text-red-600">{t('admin.users.deleteDialog.failed')}</p>}
          <DialogFooter>
            <Button type="button" variant="outline" onClick={() => close(false)}>{t('common.cancel')}</Button>
            <Button type="submit" variant="destructive" disabled={!password || busy}>
              {t(permanent ? 'admin.users.deleteDialog.confirmPermanent' : 'admin.users.deleteDialog.confirm')}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
