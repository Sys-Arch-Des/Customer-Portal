import { useRatingInput, type UseRatingInputOptions } from './useRatingInput';

export interface RatingInputProps extends UseRatingInputOptions {
  label: string;
  className?: string;
  starClassName?: string;
}

/** Accessible rating behavior with caller-owned presentation and CSS classes. */
export function RatingInputUI({ label, className, starClassName, ...options }: RatingInputProps) {
  const r = useRatingInput(options);
  return (
    <div
      role="radiogroup"
      aria-label={label}
      aria-readonly={r.readOnly}
      tabIndex={r.readOnly ? -1 : 0}
      onKeyDown={r.onKeyDown}
      className={className}
      onMouseLeave={r.hoverEnd}
    >
      {[1, 2, 3, 4, 5].map((n) => {
        const fill = Math.max(0, Math.min(1, r.shown - (n - 1)));
        return (
          <button
            key={n}
            type="button"
            role="radio"
            aria-checked={options.value === n}
            aria-label={`${n} star${n > 1 ? 's' : ''}`}
            disabled={r.readOnly}
            className={starClassName}
            style={{ ['--fill' as string]: fill }}
            onClick={() => r.select(n)}
            onMouseEnter={() => r.hoverStart(n)}
          >
            ★
          </button>
        );
      })}
    </div>
  );
}
