import { useRef, useState } from 'react';
import { staffApi } from '../../shared/staffApi';
import { FieldError, FormFeedback, fieldAttributes, passwordError, passwordFields, serverFieldErrors } from '../../shared/FormValidation';
import type { FieldErrors } from '../../shared/FormValidation';

export function PasswordChange({ onComplete }: { onComplete: () => void }) {
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState('');
  const feedback = useRef<HTMLDivElement>(null);
  const [errors, setErrors] = useState<FieldErrors>({});
  const [temporaryPassword, setTemporary] = useState('');
  const [newPassword, setNew] = useState('');
  const [confirmPassword, setConfirm] = useState('');
  const [visible, setVisible] = useState(false);

  function clearPasswords() {
    setTemporary('');
    setNew('');
    setConfirm('');
  }
  return <form noValidate onSubmit={event => {
    event.preventDefault();
    if (pending) return;
    const invalid: FieldErrors = {};
    if (!temporaryPassword) invalid.temporaryPassword = 'Enter your temporary password.';
    const passwordIssue = passwordError(newPassword);
    if (passwordIssue) invalid.newPassword = passwordIssue;
    if (newPassword !== confirmPassword) invalid.confirmPassword = 'Enter the same value as your new password.';
    setErrors(invalid);
    if (Object.keys(invalid).length > 0) {
      setMessage('Check the highlighted fields.');
      clearPasswords();
      window.setTimeout(() => feedback.current?.focus(), 0);
      return;
    }
    setPending(true);
    setMessage('');
    void staffApi('/auth/password', 'POST', { temporaryPassword, newPassword, confirmPassword }).then(onComplete).catch(async error => {
      let ended = false;
      try {
        await staffApi('/auth/session');
      } catch (status) {
        ended = status instanceof Error && 'status' in status && status.status === 401;
      }
      if (ended) {
        onComplete();
      } else {
        setErrors(serverFieldErrors(error));
        setMessage(error instanceof Error ? error.message : 'The change could not be confirmed. Try again.');
        window.setTimeout(() => feedback.current?.focus(), 0);
      }
    }).finally(() => {
      clearPasswords();
      setPending(false);
    });
  }}>
    <FormFeedback message={message} status={pending ? 'Changing password…' : undefined} errors={errors} fields={passwordFields} summaryRef={feedback} />
    <p>Set your permanent password to continue. You will then sign in again.</p>
    <label htmlFor="temporary-password">Temporary password</label>
    <input id="temporary-password" type={visible ? 'text' : 'password'} autoComplete="current-password" required value={temporaryPassword}
      {...fieldAttributes('temporaryPassword', 'temporary-password', errors)}
      onChange={event => setTemporary(event.target.value)} />
    <FieldError field="temporaryPassword" id="temporary-password" errors={errors} />
    <label htmlFor="new-password">New password</label>
    <input id="new-password" type={visible ? 'text' : 'password'} autoComplete="new-password" required value={newPassword}
      {...fieldAttributes('newPassword', 'new-password', errors, 'password-rules')} onChange={event => setNew(event.target.value)} />
    <FieldError field="newPassword" id="new-password" errors={errors} />
    <p id="password-rules" className="hint">Use at least 15 characters. Spaces are allowed. Choose a password different from your temporary password.</p>
    <label htmlFor="confirm-password">Confirm new password</label>
    <input id="confirm-password" type={visible ? 'text' : 'password'} autoComplete="new-password" required value={confirmPassword}
      {...fieldAttributes('confirmPassword', 'confirm-password', errors)}
      onChange={event => setConfirm(event.target.value)} />
    <FieldError field="confirmPassword" id="confirm-password" errors={errors} />
    <button type="button" className="secondary compact show-passwords" aria-pressed={visible} onClick={() => setVisible(value => !value)}>
      {visible ? 'Hide passwords' : 'Show passwords'}</button>
    <button disabled={pending}>{pending ? 'Changing password…' : 'Change password'}</button>
  </form>;
}
