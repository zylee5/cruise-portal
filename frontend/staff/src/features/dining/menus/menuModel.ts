/** D-01-D-02 contract §3 types and client-side checks. The backend enforces every rule again. */
import type { MealPeriod, Voyage } from '../diningModel';
import { formatDay } from '../diningModel';

export type MenuFormat = 'DISHES' | 'FILE';
export type Dish = { id?: string; name: string; description: string };
export type Section = { id?: string; name: string; dishes: Dish[]; meals?: MealPeriod[] };
export type FileStatus = 'CHECKING' | 'PASSED' | 'FAILED' | 'CANCELLED';
export type FileType = 'PDF' | 'PNG' | 'JPEG';
export type FileSummary = { id: string; status: FileStatus; failureReason: string | null; detectedType: FileType | null; sizeBytes: number | null;
  pages: number | null; originalName: string; createdAt: string; createdByName: string };
export type MenuSummary = { id: string; name: string; mealPeriod: MealPeriod; format: MenuFormat; dishCount: number; file: FileSummary | null;
  hasNote: boolean; plannedDates: string[]; otherVoyageDateCount: number; updatedAt: string; updatedByName: string; deletable: boolean; revision: number };
export type Menu = MenuSummary & { sections: Section[]; note: string | null;
  usage: { voyageId: string; voyageName: string; date: string; mealPeriod: MealPeriod }[];
  sessionsWithChanges: { sessionId: string; date: string; localStart: string; localEnd: string }[];
  pendingFile: FileSummary | null; lastFailedFile: FileSummary | null;
  /** A replacement that passed the checks. Passengers see it only after Publish changes. */
  readyFile?: FileSummary | null };
export type CellMenu = { id: string; name: string; format: MenuFormat; dishCount: number; fileType: FileType | null; hasNote: boolean };
/** A session with its own menu: changes on the base menu, a different library menu, or a note only. */
export type SessionOwnMenu = { sessionId: string; localStart: string; mode?: SessionMode; menuId?: string | null; menuName?: string | null; hasNote?: boolean };
export type Cell = { menu: CellMenu | null; note: string | null; editable: boolean; served: boolean; hasSessions: boolean;
  sessionsWithChanges: SessionOwnMenu[]; revision: number | null };
/** "Dinner 18:00 uses the permanent menu with changes": the link names what the session uses, not only that it differs. */
export function sessionMenuText(meal: string, item: SessionOwnMenu, planned: boolean) {
  const session = `${meal} ${item.localStart}`;
  if (item.mode === 'DIFFERENT' && item.menuName) return `${session} uses ${item.menuName}`;
  if (item.mode === 'CHANGED') return planned ? `${session} has changes` : `${session} uses the permanent menu with changes`;
  if (item.hasNote) return `${session} has a note`;
  return `${session} has changes`;
}
export type Plan = { voyage: Voyage; today: string; windowEnd: string; rows: { date: string; meals: Record<MealPeriod, Cell> }[] };
export type RotationItem = { date: string; menuId: string; menuName: string; result: 'SET' | 'SKIPPED'; reason: string | null; removesChangesAt?: string[];
  /** Sessions that already use this menu as their different menu. They follow the plan from then on. */
  followsPlanAt?: string[] };
/** "07:00", "07:00 and 09:00", "07:00, 08:00 and 09:00". */
export function timeList(times: string[]) {
  return times.length <= 1 ? (times[0] ?? '') : `${times.slice(0, -1).join(', ')} and ${times[times.length - 1]}`;
}
export type Permanent = { sections: Section[]; revision: number; updatedAt: string | null; updatedByName: string | null };
export type Change = { type: 'REPLACE'; dishId: string; name: string; description: string } | { type: 'REMOVE'; dishId: string }
  | { type: 'ADD'; sectionId: string; name: string; description: string };
export type SessionMode = 'PLANNED' | 'CHANGED' | 'DIFFERENT';
export type SessionMenu = {
  session: { id: string; restaurantId: string; voyageId: string; sessionDate: string; mealPeriod: MealPeriod; localStart: string; localEnd: string };
  base: { kind: 'PLANNED' | 'PERMANENT' | 'NONE'; menu: { id: string | null; name: string | null; format: MenuFormat; sections: Section[]; fileType: FileType | null } | null };
  mode: SessionMode; menuId: string | null; changes: Change[]; note: string | null; editable: boolean; revision: number;
};

export const LIMITS = { menuName: 80, sectionName: 60, dishName: 80, description: 200, note: 300, sections: 20, dishesPerSection: 40, dishes: 200,
  rotation: 14, fileBytes: 5 * 1024 * 1024 } as const;
const length = (value: string) => [...value].length;

export const dishCountLabel = (count: number) => `${count} ${count === 1 ? 'dish' : 'dishes'}`;
export const fileSize = (bytes: number | null) => bytes === null ? '' : bytes >= 1024 * 1024
  ? `${(bytes / (1024 * 1024)).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`;
/** "PDF, 1.2 MB" or "12 dishes". */
export function menuMeta(menu: Pick<MenuSummary, 'format' | 'dishCount' | 'file'>) {
  if (menu.format === 'DISHES') return dishCountLabel(menu.dishCount);
  if (!menu.file || menu.file.status !== 'PASSED') return 'No file yet';
  return [menu.file.detectedType, fileSize(menu.file.sizeBytes)].filter(Boolean).join(', ');
}
/** "Sat 7, Mon 9 Nov": the month shows once at the end when every date is in the same month. */
export function dateList(dates: string[]) {
  if (dates.length === 0) return '';
  const sorted = [...dates].sort();
  const sameMonth = sorted.every(date => date.slice(0, 7) === sorted[0].slice(0, 7));
  if (!sameMonth) return sorted.map(formatDay).join(', ');
  const parts = sorted.map(date => formatDay(date).split(' ').slice(0, 2).join(' '));
  return `${parts.join(', ')} ${formatDay(sorted[sorted.length - 1]).split(' ')[2]}`;
}
export const failureText: Record<string, string> = {
  TOO_LARGE: 'The file is larger than 5 MB.',
  UNSUPPORTED_TYPE: 'The file is not a PDF, PNG or JPEG.',
  UNREADABLE: 'The file could not be read. It may be damaged or protected with a password.',
  TOO_MANY_PAGES: 'The PDF has more than 10 pages.',
  IMAGE_TOO_LARGE: 'The image is larger than 6000 px on its long side.',
  MALWARE_FOUND: 'The file did not pass the security check.',
  SCAN_UNAVAILABLE: 'The security check is not available now. Try again later.',
};

export type EditorErrors = Record<string, string>;
/** Checks the sections of a dish menu or the permanent menu. Keys are input ids. */
export function sectionErrors(sections: Section[], permanent: boolean): EditorErrors {
  const errors: EditorErrors = {};
  if (!permanent && sections.length === 0) errors['sections'] = 'Add at least one section with a dish.';
  if (sections.length > LIMITS.sections) errors['sections'] = `Use ${LIMITS.sections} sections or fewer.`;
  let total = 0;
  sections.forEach((section, s) => {
    const name = section.name.trim();
    if (!name) errors[`sec-${s}`] = 'Enter a section name.';
    else if (length(name) > LIMITS.sectionName) errors[`sec-${s}`] = `Use ${LIMITS.sectionName} characters or fewer.`;
    if (permanent && (!section.meals || section.meals.length === 0)) errors[`sec-${s}-meals`] = 'Select at least one meal.';
    if (section.dishes.length === 0) errors[`sec-${s}-dishes`] = 'Add at least one dish.';
    if (section.dishes.length > LIMITS.dishesPerSection) errors[`sec-${s}-dishes`] = `Use ${LIMITS.dishesPerSection} dishes or fewer in one section.`;
    total += section.dishes.length;
    section.dishes.forEach((dish, d) => {
      const dishName = dish.name.trim();
      if (!dishName) errors[`dish-${s}-${d}`] = 'Enter a dish name.';
      else if (length(dishName) > LIMITS.dishName) errors[`dish-${s}-${d}`] = `Use ${LIMITS.dishName} characters or fewer.`;
      if (length(dish.description.trim()) > LIMITS.description) errors[`desc-${s}-${d}`] = `Use ${LIMITS.description} characters or fewer.`;
    });
  });
  if (total > LIMITS.dishes) errors['sections'] = `Use ${LIMITS.dishes} dishes or fewer in one menu.`;
  return errors;
}
/** Every screen calls the restaurant's fixed menu "the permanent menu", so a library menu cannot use that name. */
export const RESERVED_NAME = '“Permanent menu” is the restaurant’s permanent menu. Use another name.';
export function menuNameError(value: string) {
  const name = value.trim();
  if (!name) return 'Enter a menu name.';
  if (name.replace(/\s+/g, ' ').toLowerCase() === 'permanent menu') return RESERVED_NAME;
  if (length(name) > LIMITS.menuName) return `Use ${LIMITS.menuName} characters or fewer.`;
  if (/\p{Cc}/u.test(value)) return 'Remove line breaks and other control characters.';
  return undefined;
}
export const noteError = (value: string) => length(value.trim()) > LIMITS.note ? `Use ${LIMITS.note} characters or fewer.` : undefined;
export const cleanSections = (sections: Section[], permanent: boolean) => sections.map(section => ({
  ...(section.id ? { id: section.id } : {}), name: section.name.trim(), ...(permanent ? { meals: section.meals ?? [] } : {}),
  dishes: section.dishes.map(dish => ({ ...(dish.id ? { id: dish.id } : {}), name: dish.name.trim(), description: dish.description.trim() })),
}));
