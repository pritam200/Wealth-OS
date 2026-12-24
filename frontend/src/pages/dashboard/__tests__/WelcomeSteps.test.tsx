import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { clearQueryCache } from '../../../data/queryCache';
import { onboardingApi } from '../../../api/onboarding';
import { WelcomeSteps } from '../WelcomeSteps';

vi.mock('../../../api/onboarding', () => ({ onboardingApi: { checklist: vi.fn() } }));

const checklist = (gmail: boolean, current: number) =>
  vi.mocked(onboardingApi.checklist).mockResolvedValue({ data: { gmail: { connected: gmail }, current, total: 7 } } as never);

beforeEach(() => { clearQueryCache(); sessionStorage.clear(); vi.mocked(onboardingApi.checklist).mockReset(); });

describe('WelcomeSteps', () => {
  it('ticks only the steps the account has really done', async () => {
    checklist(true, 0);
    render(<WelcomeSteps hasCards={false} onNavigate={() => {}} />);
    expect(await screen.findByText('1 of 4 done')).toBeInTheDocument();
    expect(screen.getAllByText('Done')).toHaveLength(1);
  });

  it('never claims a step is done while the checklist is unavailable', async () => {
    vi.mocked(onboardingApi.checklist).mockRejectedValue(new Error('down'));
    render(<WelcomeSteps hasCards={false} onNavigate={() => {}} />);
    expect(await screen.findByText('0 of 4 done')).toBeInTheDocument();
    expect(screen.queryByText('Done')).toBeNull();
  });

  it('opens the card wallet on the "My cards" view', async () => {
    checklist(false, 0);
    const onNavigate = vi.fn();
    render(<WelcomeSteps hasCards={false} onNavigate={onNavigate} />);
    fireEvent.click(screen.getByRole('button', { name: /add your credit cards/i }));
    expect(onNavigate).toHaveBeenCalledWith(11);
    expect(sessionStorage.getItem('cards.view')).toBe('mine');
  });
});
