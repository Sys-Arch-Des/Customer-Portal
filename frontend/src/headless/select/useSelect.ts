import { useState, type ChangeEvent } from 'react';

export interface SelectOption {
  value: string;
  label: string;
  disabled?: boolean;
}

export interface UseSelectOptions {
  value: string;
  options: readonly SelectOption[];
  onValueChange: (value: string) => void;
  disabled?: boolean;
  required?: boolean;
  allowEmpty?: boolean;
}

export function isAllowedSelectValue(
  value: string,
  options: readonly SelectOption[],
  allowEmpty = true,
): boolean {
  if (value === '') return allowEmpty;
  return options.some((option) => option.value === value && !option.disabled);
}

/** Select behavior only. Pages render option elements and choose all presentation. */
export function useSelect({
  value,
  options,
  onValueChange,
  disabled = false,
  required = false,
  allowEmpty = true,
}: UseSelectOptions) {
  const [touched, setTouched] = useState(false);
  const error = touched && !disabled && required && value === '' ? 'Choose an option.' : null;

  const onChange = (event: ChangeEvent<HTMLSelectElement>) => {
    const nextValue = event.currentTarget.value;
    if (!disabled && isAllowedSelectValue(nextValue, options, allowEmpty)) onValueChange(nextValue);
  };

  return {
    value,
    disabled,
    required,
    touched,
    error,
    'aria-invalid': Boolean(error),
    onChange,
    onBlur: () => setTouched(true),
  };
}
