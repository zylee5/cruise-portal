/** Splits an ISO date (yyyy-mm-dd) into "Tue 3 Nov" and "2026". The date has no time, so the format uses UTC. */
export function voyageDate(iso: string): { day: string; year: string } {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/u.exec(iso);
  if (!match) return { day: iso, year: '' };
  const date = new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3])));
  const parts = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' }).formatToParts(date);
  const part = (type: Intl.DateTimeFormatPartTypes) => parts.find(item => item.type === type)?.value ?? '';
  return { day: `${part('weekday')} ${part('day')} ${part('month')}`, year: match[1] };
}

/** Returns the current UTC offset of an IANA time zone, for example "UTC+08:00". Returns null for an unknown zone. */
export function utcOffset(timeZone: string, at = new Date()): string | null {
  try {
    const name = new Intl.DateTimeFormat('en-US', { timeZone, timeZoneName: 'longOffset' })
      .formatToParts(at).find(part => part.type === 'timeZoneName')?.value;
    if (!name) return null;
    return name === 'GMT' ? 'UTC+00:00' : name.replace(/^GMT/u, 'UTC');
  } catch {
    return null;
  }
}

/** First letter of the first and last name, as in the staff user area. */
export function initials(givenName: string, surname: string) {
  const words = `${givenName} ${surname}`.trim().split(/\s+/u).filter(Boolean);
  if (words.length === 0) return '';
  const first = (word: string) => Array.from(word)[0].toLocaleUpperCase();
  return words.length === 1 ? first(words[0]) : first(words[0]) + first(words[words.length - 1]);
}
