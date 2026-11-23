/** M3 line icons from the approved mock. Decorative: the text next to an icon carries the meaning. */
const paths = {
  alert: <><circle cx="12" cy="12" r="8.5" /><path d="M12 7.5v5.5M12 16.5h.01" /></>,
  card: <><rect x="3" y="5.5" width="18" height="13" rx="2.5" /><path d="M3 10h18M7 15h4" /></>,
  check: <path d="m5.5 12.5 4 4 9-9" />,
  clock: <><circle cx="12" cy="12" r="8" /><path d="M12 8v4.5l3 1.8" /></>,
  file: <><path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8Z" /><path d="M14 3v5h5" /></>,
  grip: <path d="M9 6h.01M15 6h.01M9 12h.01M15 12h.01M9 18h.01M15 18h.01" strokeWidth="3" />,
  group: <><circle cx="9" cy="8" r="3" /><path d="M3.5 19a5.5 5.5 0 0 1 11 0" /><circle cx="17" cy="9" r="2.5" /><path d="M15.6 14.1A4.5 4.5 0 0 1 21 18.5" /></>,
  history: <path d="M4 12a8 8 0 1 0 2.4-5.7L4 8.5M4 4v4.5h4.5M12 8v4.5l3 1.8" />,
  info: <><circle cx="12" cy="12" r="8.5" /><path d="M12 11v5M12 8h.01" /></>,
  plus: <path d="M12 5.5v13M5.5 12h13" />,
  handle: <path d="M5 8h14M5 12h14M5 16h14" />,
  repeat: <path d="M4 12a8 8 0 0 1 13.7-5.6L20 8.5M20 4v4.5h-4.5M20 12a8 8 0 0 1-13.7 5.6L4 15.5M4 20v-4.5h4.5" />,
  search: <><circle cx="11" cy="11" r="6.5" /><path d="m16 16 4.5 4.5" /></>,
  seat: <path d="M7 4v8.5h10M7 12.5V20M17 12.5V20M7 8.5h7.5a2.5 2.5 0 0 1 2.5 2.5v1.5" />,
  stop: <><circle cx="12" cy="12" r="8.5" /><path d="M8.5 8.5l7 7" /></>,
  swap: <path d="M5 9h13l-3.5-3.5M19 15H6l3.5 3.5" />,
  user: <><circle cx="12" cy="8" r="3.5" /><path d="M5 20a7 7 0 0 1 14 0" /></>,
  walk: <><circle cx="13" cy="4.5" r="1.8" /><path d="M10 21l2-6 3 3v3M8 12l2-4.5 3.5 1 2 3.5 2.5 1M12 15l-1-4" /></>,
  x: <path d="M7 7l10 10M17 7 7 17" />,
  eye: <><path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12Z" /><circle cx="12" cy="12" r="3" /></>,
} as const;
export type IconName = keyof typeof paths;

export function Icon({ name }: { name: IconName }) {
  return <svg className="ico" viewBox="0 0 24 24" aria-hidden="true" focusable="false">{paths[name]}</svg>;
}
