import { useRef, useState } from 'react';
import type { ReactElement } from 'react';
import { Icon } from '../../../shared/m3Icons';

/**
 * Scanner abstraction (TDD §7.4). A business page receives one opaque credential for each scan.
 * Phase 1 has one adapter: the simulated scanner. A hardware reader adds another adapter and keeps the page unchanged.
 */
export type ScanHandler = (credential: string) => void;
export type ScannerAdapter = {
  label: string;
  Field: (props: { onScan: ScanHandler; disabled: boolean }) => ReactElement;
};

function SimulatedField({ onScan, disabled }: { onScan: ScanHandler; disabled: boolean }) {
  // The value stays only until the scan. The field never shows it, and the page keeps no copy.
  const [value, setValue] = useState('');
  const input = useRef<HTMLInputElement>(null);
  function submit() {
    const credential = value;
    setValue('');
    if (!credential.trim()) return;
    onScan(credential);
    input.current?.focus();
  }
  return <form className="scan-row" onSubmit={event => { event.preventDefault(); submit(); }}>
    <input ref={input} type="password" aria-label="Card credential" placeholder="Scan or type a test card" autoComplete="off"
      spellCheck={false} value={value} disabled={disabled} onChange={event => setValue(event.target.value)} />
    <button type="submit" disabled={disabled}>Scan</button>
  </form>;
}

export const simulatedScanner: ScannerAdapter = { label: 'Simulated scanner', Field: SimulatedField };

export function ScannerBadge({ adapter }: { adapter: ScannerAdapter }) {
  return <span className="sim"><Icon name="card" />{adapter.label}</span>;
}
