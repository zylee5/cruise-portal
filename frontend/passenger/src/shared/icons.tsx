/** Line icons from the approved passenger dining mock. Decorative: the text beside each icon carries the meaning. */
const paths: Record<string, React.ReactNode> = {
  back: <path d="m14.5 6-6 6 6 6" />,
  chev: <path d="m9.5 6 6 6-6 6" />,
  close: <path d="M6.5 6.5l11 11M17.5 6.5l-11 11" />,
  clock: <><circle cx="12" cy="12" r="8" /><path d="M12 8v4.5l3 1.8" /></>,
  info: <><circle cx="12" cy="12" r="8.5" /><path d="M12 11v5M12 8h.01" /></>,
  alert: <><circle cx="12" cy="12" r="8.5" /><path d="M12 7.5v5.5M12 16.5h.01" /></>,
  check: <path d="m5.5 12.5 4 4 9-9" />,
  swap: <path d="M5 9h13l-3.5-3.5M19 15H6l3.5 3.5" />,
  plus: <path d="M12 5.5v13M5.5 12h13" />,
  menu: <><path d="M6 3.5h12a1 1 0 0 1 1 1v15a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-15a1 1 0 0 1 1-1Z" /><path d="M9 8h6M9 12h6M9 16h4" /></>,
  ext: <path d="M14 4h6v6M20 4l-9 9M18 14v4a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4" />,
  door: <><path d="M9 8V6a2 2 0 0 1 2-2h7a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-2" /><path d="M3 12h13l-3-3M13 15l3-3" /></>,
};

export type IconName = keyof typeof paths;

export function Icon({ name, className = 'ico' }: { name: IconName; className?: string }) {
  return <svg className={className} viewBox="0 0 24 24" aria-hidden="true" focusable="false">{paths[name]}</svg>;
}
