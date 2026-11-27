import { useEffect, useState } from 'react';
import type { RefObject } from 'react';
import { Icon } from '../../shared/icons';
import { PassengerApiError, passengerApi } from '../../shared/passengerApi';
import { dayName, mealName } from './diningFormat';

/** D-01-D-02 contract §3: the menu of one session in the passenger window. */
type MenuSection = { name: string; dishes: { name: string; description: string | null }[] };
export type PassengerMenu = {
  name: string | null; notes: string[]; format: 'DISHES' | 'FILE'; sections: MenuSection[];
  file: { id: string; detectedType: 'PDF' | 'PNG' | 'JPEG'; sizeBytes: number; pages: number | null } | null; everyDay: MenuSection[];
};
export type SessionMenuResponse = {
  session: { id: string; restaurantName: string; sessionDate: string; mealPeriod: string; localStart: string; localEnd: string };
  menu: PassengerMenu | null;
};

const size = (bytes: number) => bytes >= 1024 * 1024 ? `${(bytes / (1024 * 1024)).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;

function Sections({ sections, className = 'card menu-card' }: { sections: MenuSection[]; className?: string }) {
  return <>{sections.map((section, index) => <section key={index} className={className} aria-label={section.name}>
    <h2>{section.name}</h2>
    <ul className="dishes">{section.dishes.map((dish, d) => <li key={d}><span className="dn-name">{dish.name}</span>
      {dish.description && <span className="dn-desc">{dish.description}</span>}</li>)}</ul>
  </section>)}</>;
}

export function SessionMenuPage({ sessionId, heading, onSignedOut, backHref }: {
  sessionId: string; heading: RefObject<HTMLHeadingElement | null>; onSignedOut: () => void; backHref: string;
}) {
  const [data, setData] = useState<SessionMenuResponse | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'failed'>('loading');
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let active = true;
    passengerApi<SessionMenuResponse>(`/dining/sessions/${encodeURIComponent(sessionId)}/menu`).then(body => {
      if (!active) return;
      setData(body);
      setState(body ? 'ready' : 'missing');
    }, (error: unknown) => {
      if (!active) return;
      if (error instanceof PassengerApiError && error.status === 401) onSignedOut();
      else setState(error instanceof PassengerApiError && error.status === 404 ? 'missing' : 'failed');
    });
    return () => { active = false; };
  }, [sessionId, attempt, onSignedOut]);

  const session = data?.session;
  const menu = data?.menu;
  const title = session ? `${mealName(session.mealPeriod)} menu` : 'Menu';
  return <main className="page menu-page">
    <div className="back"><a className="iconbtn" href={backHref} aria-label="Back to Dining"><Icon name="back" /></a>
      <h1 ref={heading} tabIndex={-1}>{title}</h1></div>
    {state === 'loading' && <section className="card"><p role="status" className="loading">Loading the menu…</p></section>}
    {state === 'missing' && <section className="card empty"><h2>This menu is not available</h2>
      <p>Menus show for the sessions of today and the next two days.</p></section>}
    {state === 'failed' && <section className="card empty"><h2>The menu could not load</h2>
      <p role="alert">Check your connection to the ship network.</p>
      <button type="button" className="secondary compact" onClick={() => { setState('loading'); setAttempt(value => value + 1); }}>Try again</button></section>}
    {state === 'ready' && session && <>
      <p className="menu-for"><b>{session.restaurantName}</b><br />{dayName(session.sessionDate)}, {session.localStart}–{session.localEnd}</p>
      {!menu ? <section className="card empty"><Icon name="menu" /><h2>No menu yet</h2></section> : <>
        {menu.name && <h2 className="theme">{menu.name}</h2>}
        {menu.notes.length > 0 && <div className="addendum" role="note"><Icon name="info" /><div><strong>Note from the restaurant</strong>
          {/* One note is plain text. Two or more (session, date, menu) are a list, so each reads as its own note. */}
          {menu.notes.length === 1 ? <p>{menu.notes[0]}</p>
            : <ul className="notes">{menu.notes.map((note, index) => <li key={index}>{note}</li>)}</ul>}</div></div>}
        {menu.format === 'FILE' && menu.file ? <section className="card filemenu" aria-label="Menu file">
          <span className="fthumb">{menu.file.detectedType}</span>
          <div><h2>Menu file</h2><p className="muted">{[menu.file.detectedType, size(menu.file.sizeBytes)].join(', ')}{menu.file.pages ? ` · ${menu.file.pages} ${menu.file.pages === 1 ? 'page' : 'pages'}` : ''}</p></div>
          <a className="button" href={`/api/v1/passenger/dining/menu-files/${menu.file.id}`} target="_blank" rel="noopener noreferrer">
            <Icon name="ext" />Open the menu<span className="sr-only"> (opens in a new tab)</span></a>
        </section> : <Sections sections={menu.sections} />}
        {menu.everyDay.length > 0 && <><h2 className="grp">Available every day</h2><Sections sections={menu.everyDay} className="card menu-card every" /></>}
      </>}
    </>}
  </main>;
}
