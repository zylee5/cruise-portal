import { useId } from 'react';

export function HorizonArt({ className }: { className?: string }) {
  const moon = useId();
  return <svg className={className} viewBox="0 0 248 190" aria-hidden="true" focusable="false">
    <defs><clipPath id={moon}><circle cx="124" cy="330" r="190" /></clipPath></defs>
    <path d="M36 54L37.6 58.4L42 60L37.6 61.6L36 66L34.4 61.6L30 60L34.4 58.4Z" fill="#FFE08F" />
    <path d="M210 31.5L211.2 34.8L214.5 36L211.2 37.2L210 40.5L208.8 37.2L205.5 36L208.8 34.8Z" fill="#FFE08F" />
    <g transform="translate(124 148) rotate(-3) scale(3.4)">
      <path d="M-20 -8H20L15 0H-16Z" fill="#EAF4FB" />
      <rect x="-18.5" y="-6.4" width="37" height="1.2" fill="#E8836A" />
      <rect x="-17" y="-14" width="34" height="6" rx="1.5" fill="#EAF4FB" />
      <rect x="-15" y="-11.5" width="30" height="1.3" fill="#2A77A0" />
      <rect x="-12" y="-19.5" width="22" height="5.5" rx="1.5" fill="#EAF4FB" />
      <rect x="-10" y="-17.3" width="18" height="1.1" fill="#2A77A0" />
      <rect x="2" y="-24" width="8" height="4.5" rx="1.2" fill="#EAF4FB" />
      <rect x="3.5" y="-22.3" width="5" height="1" fill="#2A77A0" />
      <rect x="-9" y="-25" width="5" height="6" rx="1" fill="#E8836A" />
      <rect x="7" y="-28" width="1.3" height="4" fill="#EAF4FB" />
    </g>
    <circle cx="124" cy="327" r="190" fill="#FFE08F" />
    <circle cx="124" cy="330" r="190" fill="#2A77A0" />
    <g clipPath={`url(#${moon})`} fill="none" stroke="#4A9FCF" strokeWidth="2.4" strokeLinecap="round">
      <path d="M0 166q9-6 18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0" />
      <path d="M0 180q9-6 18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0t18 0" />
    </g>
    <path d="M76 152C56 158 30 168 8 188" fill="none" stroke="#EAF4FB" strokeWidth="5" strokeLinecap="round" />
  </svg>;
}
