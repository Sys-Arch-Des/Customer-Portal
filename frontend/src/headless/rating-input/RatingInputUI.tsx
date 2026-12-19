import { useRatingInput, type UseRatingInputOptions } from './useRatingInput';

export interface RatingInputProps extends UseRatingInputOptions {
  label: string;
  variant?: 'form' | 'card' | 'summary';
  className?: string;
  starClassName?: string;
}

/** Accessible rating behavior with caller-owned presentation and CSS classes. */
export function RatingInputUI({ label, className, starClassName, variant, ...options }: RatingInputProps) {
  const mode = variant ?? (options.readOnly ? 'card' : 'form');
  const r = useRatingInput({ ...options, readOnly: options.readOnly || mode !== 'form' });
  if (mode !== 'form') {
    return (
      <span role="img" aria-label={label} className={className} data-variant={mode}>
        {[0, 1, 2, 3, 4].map(index => (
          <span key={index} aria-hidden="true" className={starClassName}
            style={{ ['--fill' as string]: Math.max(0, Math.min(1, r.shown - index)) }}>★</span>
        ))}
      </span>
    );
  }
  return (
    <div
      role="radiogroup"
      aria-label={label}
      aria-readonly={r.readOnly}
      data-variant={mode}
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
            tabIndex={(options.value ?? 1) === n ? 0 : -1}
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
