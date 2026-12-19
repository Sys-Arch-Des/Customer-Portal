import type { MouseEvent, MouseEventHandler } from 'react';

export interface UseButtonOptions {
  disabled?: boolean;
  loading?: boolean;
  onPress?: MouseEventHandler<HTMLButtonElement>;
  type?: 'button' | 'submit' | 'reset';
}

export function isButtonDisabled(disabled = false, loading = false): boolean {
  return disabled || loading;
}

/** Button behavior only. Callers render and style the native button themselves. */
export function useButton({ disabled = false, loading = false, onPress, type = 'button' }: UseButtonOptions) {
  const unavailable = isButtonDisabled(disabled, loading);

  return {
    type,
    disabled: unavailable,
    'aria-busy': loading || undefined,
    onClick: (event: MouseEvent<HTMLButtonElement>) => {
      if (unavailable) {
        event.preventDefault();
        return;
      }
      onPress?.(event);
    },
  };
}
