import { cleanup, within, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRef } from 'react';
import { SessionMenuPage } from './SessionMenu';
import type { SessionMenuResponse } from './SessionMenu';
import { ReservationPage } from './Reservation';
import type { Reservation } from '../../shared/passengerApi';

// Fictional menus and people for these disposable tests only.
const session = { id: 's1', restaurantName: 'Fictional Coral Dining', sessionDate: '2026-11-08', mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45' };
function reply(status: number, body: unknown) {
  vi.stubGlobal('fetch', vi.fn(async () => ({ ok: status < 300, status, json: async () => body }) as Response));
}
const show = () => render(<SessionMenuPage sessionId="s1" heading={createRef()} onSignedOut={vi.fn()} backHref="#/dining" />);
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe('D-01 passenger session menu', () => {
  it('shows the menu name, the notes, the dishes, then Available every day', async () => {
    reply(200, { session, menu: { name: 'Italian night', notes: ['Chef’s table tasting course added at 20:30.'], format: 'DISHES', file: null,
      sections: [{ name: 'Mains', dishes: [{ name: 'Seared snapper', description: 'Herb butter.' }] }],
      everyDay: [{ name: 'Every evening', dishes: [{ name: 'Sirloin steak', description: null }] }] } } satisfies SessionMenuResponse);
    show();
    expect(await screen.findByRole('heading', { level: 2, name: 'Italian night' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Dinner menu' })).toBeInTheDocument();
    expect(screen.getByRole('note')).toHaveTextContent('Note from the restaurantChef’s table tasting course added at 20:30.');
    // One note is plain text, with no list.
    expect(within(screen.getByRole('note')).queryByRole('list')).not.toBeInTheDocument();
    expect(screen.getByText('Seared snapper')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Available every day' })).toBeInTheDocument();
    expect(screen.getByText('Sirloin steak')).toBeInTheDocument();
    expect(screen.queryByText(/Replaced|Removed|changed/i)).not.toBeInTheDocument();
  });

  it('lists two or more notes, so each reads as its own note', async () => {
    reply(200, { session, menu: { name: 'Italian night', notes: ['Window tables only.', 'Tiramisu tonight.'], format: 'DISHES', file: null,
      sections: [{ name: 'Mains', dishes: [{ name: 'Seared snapper', description: null }] }], everyDay: [] } } satisfies SessionMenuResponse);
    show();
    const items = within(await screen.findByRole('note')).getAllByRole('listitem');
    expect(items.map(item => item.textContent)).toEqual(['Window tables only.', 'Tiramisu tonight.']);
  });

  it('shows the permanent menu alone with no message when no menu is planned', async () => {
    reply(200, { session, menu: { name: null, notes: [], format: 'DISHES', file: null, everyDay: [],
      sections: [{ name: 'Every evening', dishes: [{ name: 'Sirloin steak', description: 'Peppercorn sauce.' }] }] } });
    show();
    expect(await screen.findByRole('heading', { level: 2, name: 'Every evening' })).toBeInTheDocument();
    expect(screen.queryByText('Available every day')).not.toBeInTheDocument();
    expect(screen.queryByText(/not published|No menu yet/)).not.toBeInTheDocument();
  });

  it('says No menu yet when nothing applies, and links a file menu through the passenger API', async () => {
    reply(200, { session, menu: null });
    show();
    expect(await screen.findByRole('heading', { name: 'No menu yet' })).toBeInTheDocument();
    cleanup();
    reply(200, { session, menu: { name: 'Full breakfast', notes: [], format: 'FILE', sections: [], everyDay: [],
      file: { id: 'f1', detectedType: 'PDF', sizeBytes: 1258291, pages: 2 } } });
    show();
    expect(await screen.findByText('PDF, 1.2 MB · 2 pages')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Open the menu/ })).toHaveAttribute('href', '/api/v1/passenger/dining/menu-files/f1');
  });

  it('explains a session outside the window', async () => {
    reply(404, { code: 'SESSION_NOT_FOUND', message: 'Not found' });
    show();
    expect(await screen.findByRole('heading', { name: 'This menu is not available' })).toBeInTheDocument();
  });
});

describe('D-05 released place', () => {
  it('shows Place released with the time on the line of that person', async () => {
    const person = (id: string, givenName: string, extra = {}) => ({ passengerId: id, givenName, surname: 'Sample', minor: false, ...extra });
    const reservation = { id: 'r1', status: 'ACTIVE', revision: 4, createdBy: person('iris', 'Iris'), manager: person('iris', 'Iris'),
      session: { id: 's1', restaurantName: 'Fictional Coral Dining', sessionDate: '2026-11-08', mealPeriod: 'DINNER', localStart: '18:00', localEnd: '19:45',
        startsAt: '2026-11-08T10:00:00Z', endsAt: '2099-11-08T11:45:00Z' },
      attendees: [person('iris', 'Iris'), person('joel', 'Joel', { status: 'RELEASED', releasedAt: '18:23' }), person('kai', 'Kai', { minor: true })],
      viewer: { passengerId: 'iris', manager: true, attendee: true }, addUntilLocal: null, changeUntilLocal: '2026-11-08T18:00' } as unknown as Reservation;
    reply(200, reservation);
    render(<ReservationPage id="r1" heading={createRef()} onSignedOut={vi.fn()} backHref="#/plans" />);
    const joel = (await screen.findByText('Joel Sample')).closest('li')!;
    expect(joel).toHaveTextContent('Place released at 18:23');
    expect(screen.getByText('Kai Sample').closest('li')).not.toHaveTextContent('Place released');
  });
});
