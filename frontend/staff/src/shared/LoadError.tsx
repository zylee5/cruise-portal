import type { ReactNode } from 'react';
import { Icon } from './m3Icons';

/** A part of a page that cannot load: one Distress Red line with an alert icon, at body size (DESIGN.md, Load error). */
export function LoadError({ children }: { children: ReactNode }) {
  return <div className="load-error"><Icon name="alert" /><p role="alert">{children}</p></div>;
}
