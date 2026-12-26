import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { useButton } from '../../../headless/button/useButton';
import { useSelect } from '../../../headless/select/useSelect';
import './bookings.css';

/** Shared booking presentation: details card, notice, buttons and select fields (Figma M2-09 · My bookings). */

export function Details({ title, rows, children }: {
  title: string;
  rows: [string, ReactNode][];
  children?: ReactNode;
}) {
  return (
    <section className="bk-details" aria-label={title}>
      <h2>{title}</h2>
      <dl>
        {rows.map(([label, value]) => (
          <div key={label}><dt>{label}</dt><dd>{value}</dd></div>
        ))}
      </dl>
      {children}
    </section>
  );
}

export function Notice({ title, tone = 'neutral', role, children, actions }: {
  title: string;
  tone?: 'neutral' | 'warning' | 'danger' | 'success';
  role?: 'alert' | 'status';
  children: ReactNode;
  actions?: ReactNode;
}) {
  return (
    <section className={'bk-notice bk-notice--' + tone} role={role}>
      <h2>{title}</h2>
      <p>{children}</p>
      {actions && <div className="bk-actions">{actions}</div>}
    </section>
  );
}

export function Action({ children, onPress, loading, primary = false, type = 'button' }: {
  children: ReactNode;
  onPress?: () => void;
  loading?: boolean;
  primary?: boolean;
  type?: 'button' | 'submit';
}) {
  const button = useButton({ loading, type, onPress });
  return <button {...button} className={'bk-button' + (primary ? ' bk-button--primary' : '')}>{children}</button>;
}

export function ActionLink({ to, children, primary = false, state }: {
  to: string;
  children: ReactNode;
  primary?: boolean;
  state?: unknown;
}) {
  return <Link className={'bk-button' + (primary ? ' bk-button--primary' : '')} to={to} state={state}>{children}</Link>;
}

export function CountField({ id, label, value, min, max, error, onChange, fieldRef }: {
  id: string;
  label: string;
  value: number;
  min: number;
  max: number;
  error?: string | null;
  onChange: (value: number) => void;
  fieldRef?: (node: HTMLSelectElement | null) => void;
}) {
  const top = Math.max(max, value);
  const options = Array.from({ length: top - min + 1 }, (_, i) => String(min + i)).map(v => ({ value: v, label: v }));
  const select = useSelect({ value: String(value), options, allowEmpty: false, onValueChange: next => onChange(Number(next)) });
  const errorId = id + '-error';
  return (
    <div className="bk-field">
      <label htmlFor={id}>{label}</label>
      <div className={'bk-select' + (error ? ' bk-select--error' : '')}>
        <select id={id} ref={fieldRef} value={select.value} onChange={select.onChange} onBlur={select.onBlur}
          aria-invalid={Boolean(error)} aria-describedby={error ? errorId : undefined}>
          {options.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </select>
      </div>
      {error && <p className="bk-field-error" id={errorId}>{error}</p>}
    </div>
  );
}
