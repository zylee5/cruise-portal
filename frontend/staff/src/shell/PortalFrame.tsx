import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { HorizonArt } from './HorizonArt';

export function initials(name: string | null) {
  const words = (name ?? '').trim().split(/\s+/u).filter(Boolean);
  if (words.length === 0) return '';
  const first = (word: string) => Array.from(word)[0].toLocaleUpperCase();
  return words.length === 1 ? first(words[0]) : first(words[0]) + first(words[words.length - 1]);
}

export function AuthFrame({ session, children }: {
  session?: { staffId: string; signingOut: boolean; onSignOut: () => void }; children: ReactNode;
}) {
  return <div className="auth-frame">
    <header className="auth-brand">
      <div><span className="auth-brand-name">Moon Voyager</span><span className="auth-brand-portal">Staff portal</span></div>
      <HorizonArt className="auth-art" />
    </header>
    <main className="auth-main"><div className="auth-card">
      {session && <div className="auth-session"><p>Staff ID: <strong>{session.staffId}</strong></p>
        <button type="button" className="secondary compact" disabled={session.signingOut} onClick={session.onSignOut}>
          {session.signingOut ? 'Signing out…' : 'Sign out'}</button></div>}
      {children}
    </div></main>
  </div>;
}

const focusable = 'a[href], button:not(:disabled), input:not(:disabled), [tabindex="0"]';

export type StaffSection = 'accounts' | 'roles' | 'restaurants';

export function StaffShell({ staffId, name, roleLabel, sections, active, signingOut, onSignOut, children }: {
  staffId: string; name: string | null; roleLabel: string | null; sections: StaffSection[]; active: StaffSection | null;
  signingOut: boolean; onSignOut: () => void; children: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const sidebar = useRef<HTMLElement>(null);
  const menu = useRef<HTMLButtonElement>(null);
  // The Menu button is inside the inert page body while the drawer is open. Focus it after React removes inert.
  const restoreFocus = useRef(false);
  const monogram = initials(name);

  useEffect(() => {
    if (open || !restoreFocus.current) return;
    restoreFocus.current = false;
    menu.current?.focus();
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const wide = window.matchMedia?.('(min-width: 901px)');
    const close = () => setOpen(false);
    const overflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const escape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      restoreFocus.current = true;
      setOpen(false);
    };
    sidebar.current?.querySelector<HTMLElement>(focusable)?.focus();
    wide?.addEventListener('change', close);
    document.addEventListener('keydown', escape);
    return () => {
      document.body.style.overflow = overflow;
      wide?.removeEventListener('change', close);
      document.removeEventListener('keydown', escape);
    };
  }, [open]);

  function closeDrawer() {
    restoreFocus.current = true;
    setOpen(false);
  }

  return <div className={open ? 'shell drawer-open' : 'shell'}>
    <aside ref={sidebar} id="staff-sidebar" className="sidebar" aria-label="Staff portal" onKeyDown={event => {
      if (!open || event.key !== 'Tab') return;
      const controls = Array.from(event.currentTarget.querySelectorAll<HTMLElement>(focusable));
      const first = controls[0];
      const last = controls[controls.length - 1];
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
    }}>
      <div className="sidebar-head">
        <div className="wordmark"><span className="wordmark-name">Moon Voyager</span><span className="wordmark-portal">Staff portal</span></div>
        <button type="button" className="drawer-close" aria-label="Close menu" onClick={closeDrawer}>
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.25" strokeLinecap="round" aria-hidden="true" focusable="false">
            <path d="M6 6l12 12M18 6L6 18" />
          </svg>Close</button>
      </div>
      {sections.some(section => section !== 'restaurants') && <nav className="sidebar-nav" aria-label="Administration">
        <p className="sidebar-group" aria-hidden="true">Administration</p>
        {sections.includes('accounts') && <a className="nav-item" href="#/accounts" aria-current={active === 'accounts' ? 'page' : undefined} onClick={() => { if (open) closeDrawer(); }}>
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true" focusable="false">
            <circle cx="9" cy="8" r="3.5" /><path d="M2 20c0-4 3-6 7-6s7 2 7 6M17 5a3.5 3.5 0 010 6" />
          </svg>Staff accounts</a>}
        {sections.includes('roles') && <a className="nav-item" href="#/roles" aria-current={active === 'roles' ? 'page' : undefined} onClick={() => { if (open) closeDrawer(); }}>
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" aria-hidden="true" focusable="false">
            <path d="M12 3l7 3v5c0 4.5-3 8-7 10-4-2-7-5.5-7-10V6z" /><path d="M9 12l2 2 4-4" />
          </svg>Roles</a>}
      </nav>}
      {sections.includes('restaurants') && <nav className="sidebar-nav" aria-label="Dining">
        <p className="sidebar-group" aria-hidden="true">Dining</p>
        <a className="nav-item" href="#/restaurants" aria-current={active === 'restaurants' ? 'page' : undefined} onClick={() => { if (open) closeDrawer(); }}>
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
            <path d="M7 3v8M4.5 3v5a2.5 2.5 0 005 0V3M7 11v10M17 21V3c-2.2 0-4 2.7-4 6.5V14h4" />
          </svg>Restaurants</a>
      </nav>}
      <div className="sidebar-foot">
        <button type="button" className="sign-out" disabled={signingOut} onClick={onSignOut}>{signingOut ? 'Signing out…' : 'Sign out'}</button>
      </div>
      <HorizonArt className="sidebar-art" />
    </aside>
    <div className="drawer-backdrop" aria-hidden="true" onClick={closeDrawer} />
    <div className="shell-body" inert={open}>
      <header className="topbar">
        <button ref={menu} type="button" className="menu-button" aria-expanded={open} aria-controls="staff-sidebar" onClick={() => setOpen(true)}>
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true" focusable="false">
            <path d="M4 7h16M4 12h16M4 17h16" />
          </svg>Menu</button>
        <div className="user-area" title={roleLabel ? `Staff ID: ${staffId}` : undefined}>
          {monogram && <span className="avatar" aria-hidden="true">{monogram}</span>}
          <span className="user-text">
            {name && <span className="user-name">{name}</span>}
            {roleLabel
              ? <span className="user-id"><span className="sr-only">Role: </span>{roleLabel}<span className="sr-only">. Staff ID: {staffId}</span></span>
              : <span className="user-id"><span className="sr-only">Staff ID: </span>{staffId}</span>}
          </span>
        </div>
      </header>
      {children}
    </div>
  </div>;
}
