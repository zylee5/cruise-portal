import type { Ref } from 'react';
import { StaffApiError } from './staffApi';

export type FieldErrors = Record<string, string>;
export type FieldInfo = Record<string, { id: string; label: string }>;
export type IdentityInput = { fullName: string; dateOfBirth: string; documentType: string; issuingCountry: string; documentNumber: string; expirationDate: string | null };
export const identityFields: FieldInfo = {
  fullName: { id: 'full-name', label: 'Full name' }, dateOfBirth: { id: 'birth-date', label: 'Date of birth' },
  documentType: { id: 'document-type', label: 'Document type' }, issuingCountry: { id: 'issuing-country', label: 'Issuing country' },
  documentNumber: { id: 'document-number', label: 'Document number' }, expirationDate: { id: 'expiration-date', label: 'Expiration date' },
  identityVerified: { id: 'identity-verified', label: 'Identity verification' },
  duplicateJustification: { id: 'duplicate-reason', label: 'Verification justification' },
};
export const passwordFields: FieldInfo = {
  temporaryPassword: { id: 'temporary-password', label: 'Temporary password' },
  newPassword: { id: 'new-password', label: 'New password' }, confirmPassword: { id: 'confirm-password', label: 'Confirm new password' },
};
const advice: FieldErrors = {
  fullName: 'Enter a full name of 200 characters or fewer.', dateOfBirth: 'Enter a date of birth that is not in the future.',
  documentType: 'Select a supported document type.', issuingCountry: 'Select the issuing country.',
  documentNumber: 'Enter a document number of 64 characters or fewer.', expirationDate: 'Enter a valid expiration date.',
  temporaryPassword: 'Choose a temporary password of 15 characters or more.',
  newPassword: 'Choose a different password of 15 characters or more.',
  reason: 'Enter a reason of 500 characters or fewer, without line breaks.',
  q: 'Enter 100 characters or fewer, without line breaks.',
  confirmPassword: 'Enter the same value as your new password.', duplicateJustification: 'Explain how you verified that this is a different person.',
};

export function serverFieldErrors(error: unknown): FieldErrors {
  if (!(error instanceof StaffApiError)) return {};
  const errors: FieldErrors = {};
  for (const name of error.fields) {
    const field = name.startsWith('identity.') ? name.slice(9) : name;
    if (advice[field]) errors[field] = advice[field];
  }
  if (error.code === 'DUPLICATE_IDENTITY') errors.documentNumber = 'This document is already associated with a staff identity. Check its type, country, and number.';
  return errors;
}

export function searchError(value: string): string | undefined {
  return [...value.trim()].length > 100 || /\p{Cc}/u.test(value) ? advice.q : undefined;
}

export function passwordError(value: string): string | undefined {
  const length = [...value].length;
  if (length === 0) return 'Use 15 or more characters.';
  if (length < 15) return `This password has ${length} ${length === 1 ? 'character' : 'characters'}. Use 15 or more.`;
  if (new TextEncoder().encode(value).length > 256) return 'This password is too long. Try a shorter one.';
  return undefined;
}

export function identityErrors(identity: IdentityInput, today: string): FieldErrors {
  const errors: FieldErrors = {};
  if (!identity.fullName.trim()) errors.fullName = 'Enter the full name.';
  else if ([...identity.fullName].length > 200) errors.fullName = 'Use 200 characters or fewer.';
  if (!identity.dateOfBirth) errors.dateOfBirth = 'Enter the date of birth.';
  else if (identity.dateOfBirth > today) errors.dateOfBirth = 'The date of birth cannot be in the future.';
  if (!identity.issuingCountry) errors.issuingCountry = advice.issuingCountry;
  if (!identity.documentNumber.replace(/[\s-]/gu, '')) errors.documentNumber = 'Enter the document number.';
  else if ([...identity.documentNumber].length > 64) errors.documentNumber = 'Use 64 characters or fewer.';
  if (identity.documentType === 'PASSPORT' && !identity.expirationDate) errors.expirationDate = 'Enter the passport expiration date.';
  return errors;
}

export function fieldAttributes(field: string, id: string, errors: FieldErrors, hint?: string) {
  return { 'aria-invalid': errors[field] ? true as const : undefined,
    'aria-describedby': [hint, errors[field] ? `${id}-error` : undefined].filter(Boolean).join(' ') || undefined };
}

export function FieldError({ field, id, errors }: { field: string; id: string; errors: FieldErrors }) {
  return errors[field] ? <p className="field-error" id={`${id}-error`}>{errors[field]}</p> : null;
}

export function FormFeedback({ message, status, errors, fields, summaryRef }: {
  message: string; status?: string; errors: FieldErrors; fields: FieldInfo; summaryRef: Ref<HTMLDivElement>;
}) {
  const invalid = Boolean(message) || Object.keys(errors).length > 0;
  return <div ref={summaryRef} tabIndex={-1} role={invalid ? 'alert' : 'status'} aria-live={invalid ? 'assertive' : 'polite'}
    className={invalid ? 'error-summary' : 'form-feedback'}>
    {(message || status) && <p>{message || status}</p>}
    {Object.keys(errors).length > 0 && <ul>{Object.entries(errors).filter(([field]) => fields[field]).map(([field, text]) =>
      <li key={field}><a href={`#${fields[field].id}`} onClick={event => {
        event.preventDefault();
        document.getElementById(fields[field].id)?.focus();
      }}>{fields[field].label}: {text}</a></li>)}</ul>}
  </div>;
}
