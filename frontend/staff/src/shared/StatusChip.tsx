/** Account state chip, shared by the staff account pages and the role page (F-06, F-08.1). */
const stateLabel = (state: string) => ({ PENDING_ACTIVATION: 'Pending activation', ACTIVE: 'Active', DISABLED: 'Disabled', ARCHIVED: 'Archived' }[state] ?? state);

export function StatusChip({ state }: { state: string }) {
  return <span className={`status-chip status-${state.toLowerCase()}`}>{stateLabel(state)}</span>;
}
