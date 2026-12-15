import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import AccountDeletion from './AccountDeletion';
import { profileService } from '@/services/profileService';

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }));
vi.mock('@/services/profileService', () => ({ profileService: { deletionProgress: vi.fn() } }));

const show = () => render(<MemoryRouter><AccountDeletion /></MemoryRouter>);

describe('AccountDeletion', () => {
  beforeEach(() => vi.mocked(profileService.deletionProgress).mockReset());

  it.each(['ACCEPTED', 'CLEANING', 'RETRY_WAIT', 'NEEDS_VERIFICATION', 'PURGED'])(
    'shows the %s state',
    async (state) => {
      vi.mocked(profileService.deletionProgress).mockResolvedValue({
        state: state as 'PURGED', requestedAt: '2026-01-01T00:00:00', completedAt: null,
      });
      show();
      expect(await screen.findByText(`purgeState.${state}`)).toBeInTheDocument();
    },
  );

  it('says when this browser has no deletion to follow', async () => {
    vi.mocked(profileService.deletionProgress).mockResolvedValue(null);
    show();
    expect(await screen.findByText('accountDeletion.notFound')).toBeInTheDocument();
  });
});
