import { useState, type KeyboardEvent } from 'react';

export interface UseRatingInputOptions {
  value: number | null;
  onChange?: (value: number) => void;
  readOnly?: boolean;
}

/** Selection rule: only whole stars 1-5, and nothing when read-only. */
export function isSelectable(n: number, readOnly = false): boolean {
  return !readOnly && Number.isInteger(n) && n >= 1 && n <= 5;
}

/**
 * Headless rating behaviour: integers 1-5 only, hover preview, keyboard support.
 * Knows nothing about reviews and never calls a service.
 */
export function useRatingInput({ value, onChange, readOnly = false }: UseRatingInputOptions) {
  const [hover, setHover] = useState<number | null>(null);

  const select = (n: number) => {
    if (!isSelectable(n, readOnly)) return;
    onChange?.(n);
  };

  const onKeyDown = (event: KeyboardEvent) => {
    if (readOnly) return;
    const current = value ?? 0;
    if (event.key === 'ArrowRight' || event.key === 'ArrowUp') select(Math.min(5, current + 1));
    if (event.key === 'ArrowLeft' || event.key === 'ArrowDown') select(Math.max(1, current - 1));
  };

  return {
    shown: hover ?? value ?? 0,
    readOnly,
    select,
    onKeyDown,
    hoverStart: (n: number) => !readOnly && setHover(n),
    hoverEnd: () => setHover(null),
  };
}
