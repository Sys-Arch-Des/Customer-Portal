import { useState, type ChangeEvent, type InputHTMLAttributes } from 'react';

export interface TextFieldValidationOptions {
  required?: boolean;
  maxLength?: number;
  validate?: (value: string) => string | null | undefined;
  requiredMessage?: string;
}

export interface UseTextFieldOptions extends TextFieldValidationOptions {
  value: string;
  onValueChange: (value: string) => void;
  disabled?: boolean;
  readOnly?: boolean;
  id?: string;
  name?: string;
  type?: InputHTMLAttributes<HTMLInputElement>['type'];
}

export function getTextFieldError(value: string, options: TextFieldValidationOptions = {}): string | null {
  if (options.required && value.trim().length === 0) return options.requiredMessage ?? 'This field is required.';
  if (options.maxLength !== undefined && value.length > options.maxLength) {
    return `Use ${options.maxLength} characters or fewer.`;
  }
  return options.validate?.(value) ?? null;
}

/** Controlled field behavior and validation; the page owns labels, markup and styling. */
export function useTextField({
  value,
  onValueChange,
  disabled = false,
  readOnly = false,
  required = false,
  maxLength,
  validate,
  requiredMessage,
  id,
  name,
  type = 'text',
}: UseTextFieldOptions) {
  const [touched, setTouched] = useState(false);
  const error = touched && !disabled && !readOnly
    ? getTextFieldError(value, { required, maxLength, validate, requiredMessage })
    : null;

  const onChange = (event: ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
    if (!disabled && !readOnly) onValueChange(event.currentTarget.value);
  };

  return {
    id,
    name,
    type,
    value,
    disabled,
    readOnly,
    required,
    maxLength,
    touched,
    error,
    'aria-invalid': Boolean(error),
    onChange,
    onBlur: () => setTouched(true),
  };
}
