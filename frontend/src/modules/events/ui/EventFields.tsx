import type { ReactNode } from 'react';
import { useSelect, type SelectOption } from '../../../headless/select/useSelect';
import { useTextField } from '../../../headless/text-field/useTextField';

interface FieldProps {
  id: string;
  label: string;
  value: string;
  error?: string;
  disabled?: boolean;
  onChange: (value: string) => void;
}

function Field({ id, label, error, wide, children }: {
  id: string;
  label: string;
  error?: string;
  wide?: boolean;
  children: ReactNode;
}) {
  return (
    <div className={'bk-field' + (wide ? ' ev-field--wide' : '')}>
      <label htmlFor={id}>{label}</label>
      {children}
      {error && <p className="bk-field-error" id={id + '-error'}>{error}</p>}
    </div>
  );
}

const invalid = (id: string, error?: string) => ({
  'aria-invalid': Boolean(error),
  'aria-describedby': error ? id + '-error' : undefined,
});

// Without `empty`, the first option asks for a choice.
export function SelectField({ id, label, value, error, disabled, onChange, options, empty = 'Choose an option' }:
FieldProps & { options: SelectOption[]; empty?: string }) {
  const select = useSelect({ value, options, disabled, onValueChange: onChange });
  return (
    <Field id={id} label={label} error={error}>
      <div className={'bk-select' + (error ? ' bk-select--error' : '')}>
        <select id={id} value={select.value} disabled={select.disabled} onChange={select.onChange}
          onBlur={select.onBlur} {...invalid(id, error)}>
          <option value="">{empty}</option>
          {options.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </select>
      </div>
    </Field>
  );
}

export function TextField({ id, label, value, error, disabled, onChange, type, maxLength, min, multiline }:
FieldProps & { type?: 'text' | 'date'; maxLength?: number; min?: string; multiline?: boolean }) {
  const field = useTextField({ id, value, disabled, maxLength, type, onValueChange: onChange });
  const shared = {
    id, value: field.value, disabled: field.disabled, maxLength: field.maxLength,
    onChange: field.onChange, onBlur: field.onBlur, ...invalid(id, error),
  };
  return (
    <Field id={id} label={label} error={error} wide={multiline}>
      {multiline ? <textarea className="ev-input" rows={4} {...shared} />
        : <input className="ev-input" type={field.type} min={min} {...shared} />}
    </Field>
  );
}
