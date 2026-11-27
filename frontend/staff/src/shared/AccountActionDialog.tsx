import { useEffect, useRef } from 'react';
import type { ReactNode } from 'react';

export function AccountActionDialog({ title, pending, onDismiss, wide = false, className, children }: {
  title: string; pending: boolean; onDismiss: () => void; wide?: boolean; className?: string; children: ReactNode;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const element = dialog.current;
    if (!element) return;
    const trigger = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const overflow = document.body.style.overflow;
    element.showModal();
    document.body.style.overflow = 'hidden';
    element.querySelector<HTMLElement>('[data-initial-focus]')?.focus();
    return () => {
      element.close();
      document.body.style.overflow = overflow;
      if (trigger?.isConnected) trigger.focus();
    };
  }, []);
  return <dialog ref={dialog} className={['account-action-dialog', wide ? 'wide-dialog' : '', className ?? ''].filter(Boolean).join(' ')} aria-modal="true" aria-labelledby="account-action-title"
    aria-describedby="account-action-description" tabIndex={-1} onKeyDown={event => {
      if (event.key !== 'Tab') return;
      const controls = Array.from(event.currentTarget.querySelectorAll<HTMLElement>(
        'button:not(:disabled), input:not(:disabled), select:not(:disabled), a[href], [tabindex="0"]',
      ));
      const first = controls[0];
      const last = controls[controls.length - 1];
      if (!first) {
        event.preventDefault();
        event.currentTarget.focus();
      } else if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    }} onCancel={event => {
      event.preventDefault();
      if (!pending) onDismiss();
    }}>
    <h2 id="account-action-title">{title}</h2>
    {children}
  </dialog>;
}
