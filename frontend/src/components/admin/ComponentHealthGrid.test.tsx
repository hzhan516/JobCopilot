import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

import ComponentHealthGrid from './ComponentHealthGrid';

const health = {
  postgres: true,
  redis: false,
  rabbitmq: true,
  aiService: true,
  minio: false,
  minioStatus: 'unknown' as const,
};

describe('ComponentHealthGrid', () => {
  it('renders exactly the five components, not the status field', () => {
    render(<ComponentHealthGrid health={health} />);

    expect(screen.getAllByRole('listitem')).toHaveLength(5);
    expect(screen.queryByText('minioStatus')).not.toBeInTheDocument();
  });

  it.each(['ready', 'unavailable', 'unknown'] as const)('labels MinIO as %s', (minioStatus) => {
    render(<ComponentHealthGrid health={{ ...health, minioStatus }} />);

    expect(screen.getByText(`admin.monitoring.minioStatus.${minioStatus}`)).toBeInTheDocument();
  });

  it('shows every component as unknown, not down, when there is no health data', () => {
    render(<ComponentHealthGrid health={null} />);

    for (const item of screen.getAllByRole('listitem')) {
      expect(item).toHaveTextContent('admin.monitoring.minioStatus.unknown');
      expect(item).not.toHaveClass('bg-red-50');
    }
  });
});
