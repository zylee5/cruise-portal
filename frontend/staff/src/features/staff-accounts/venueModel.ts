/** F-08 shared types, permission catalog, and labels. The backend enforces every rule again. */
export type VenueType = 'RESTAURANT' | 'ACTIVITY_VENUE';
export const venueTypes: VenueType[] = ['RESTAURANT', 'ACTIVITY_VENUE'];

export type Role = {
  id: string; venueType: VenueType; name: string; permissions: string[]; revision: number;
  assignedStaffCount: number; assignedVenueCount: number;
};
export type Venue = { id: string; name: string };
export type Assignment = { venueType: VenueType; venueId: string; roleId: string; roleName: string };
export type Assignments = { items: Assignment[]; assignmentRevision: number };
/** One staff member who holds a role, from GET /roles/{roleId}/assignments (F-08 Decision 13). */
export type AssignedStaff = { staffId: string; name: string; accountState: string; venues: { venueType: VenueType; venueId: string }[] };
export type AffectedStaff = { staffId: string; name: string; venues: { venueType: VenueType; venueId: string }[] };
export type RolePreview = {
  affected: AffectedStaff[]; addedPermissions: string[]; removedPermissions: string[]; revision: number; impactToken: string;
};

type PermissionInfo = { id: string; label: string; description: string };
export const permissionCatalog: Record<VenueType, PermissionInfo[]> = {
  RESTAURANT: [
    { id: 'dining.reservations.access', label: 'Reservation access', description: 'View dining reservations at the venue.' },
    { id: 'dining.attendance.scan', label: 'Attendance scans', description: 'Record guest arrival at the venue.' },
    { id: 'dining.menus.manage', label: 'Menu management', description: 'Publish and change dining menus.' },
    { id: 'dining.sessions.manage', label: 'Session management', description: 'Create and change dining sessions.' },
    { id: 'dining.late-cancellation.exception', label: 'Late cancellation exceptions', description: 'Allow a cancellation after the cutoff.' },
  ],
  ACTIVITY_VENUE: [
    { id: 'activity.sessions.manage', label: 'Session management', description: 'Create and change activity sessions.' },
    { id: 'activity.attendance.operate', label: 'Attendance operations', description: 'Record attendance at activity sessions.' },
    { id: 'activity.actual-times.confirm', label: 'Actual time confirmation', description: 'Confirm actual start and end times.' },
    { id: 'activity.attendance.correct', label: 'Attendance corrections', description: 'Correct attendance where the rules allow it.' },
  ],
};
const allPermissions = [...permissionCatalog.RESTAURANT, ...permissionCatalog.ACTIVITY_VENUE];
export const venuePermissionLabel = (id: string) => allPermissions.find(permission => permission.id === id)?.label ?? 'Other venue permission';
/** Keep the catalog order, whatever order the server used. */
export const inCatalogOrder = (type: VenueType, ids: string[]) => permissionCatalog[type].filter(permission => ids.includes(permission.id)).map(permission => permission.id);

export const venueTypeLabel = (type: VenueType) => type === 'RESTAURANT' ? 'Restaurant' : 'Activity venue';
export const roleGroupLabel = (type: VenueType) => type === 'RESTAURANT' ? 'Restaurant roles' : 'Activity venue roles';
export const roleTypeLabel = (type: VenueType) => type === 'RESTAURANT' ? 'Restaurant role' : 'Activity venue role';

export function roleNameError(value: string): string | undefined {
  const name = value.trim();
  if (!name) return 'Enter a role name.';
  if ([...name].length > 60) return 'Use 60 characters or fewer.';
  if (/\p{Cc}/u.test(value)) return 'Remove line breaks and other control characters.';
  return undefined;
}

export function usage(role: Pick<Role, 'assignedStaffCount' | 'assignedVenueCount'>) {
  if (role.assignedStaffCount === 0) return 'Not assigned';
  const staff = `${role.assignedStaffCount} staff`;
  const venues = `${role.assignedVenueCount} ${role.assignedVenueCount === 1 ? 'venue' : 'venues'}`;
  return `${staff} · ${venues}`;
}
export function usageSentence(role: Pick<Role, 'assignedStaffCount' | 'assignedVenueCount'>) {
  return `${role.assignedStaffCount} staff at ${role.assignedVenueCount} ${role.assignedVenueCount === 1 ? 'venue' : 'venues'}`;
}

/** Venue names come from the Dining and Activity modules. Staff & Access returns venue IDs only. */
export type VenueNames = Record<VenueType, Venue[]>;
export const venueName = (venues: VenueNames | null, type: VenueType, id: string) =>
  venues?.[type].find(venue => venue.id === id)?.name ?? `${venueTypeLabel(type)} (name not available)`;
