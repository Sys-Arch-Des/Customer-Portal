import { useCallback, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { bookingService, type Quote } from '../services/bookingService';

export interface StaySelection { rooms: number; adults: number; children: number }

export type StayProblem =
  | { kind: 'guests' }
  | { kind: 'unavailable' }
  | { kind: 'message'; message: string; retryable: boolean };

export const ROOM_MESSAGE = 'Select no more rooms than the total number of guests.';

function newRequestId() {
  return crypto.randomUUID();
}

/**
 * Party selection and the HTTP-18 request. One `quoteRequestId` belongs to one selection: a retry after an
 * unconfirmed outcome reuses it so the property returns the same hold, and any change starts a new one.
 */
export function useStayDetails(
  stay: { roomId: string; platformId?: string; checkIn: string; checkOut: string },
  initial: StaySelection,
  onQuoted: (quote: Quote) => void,
) {
  const [selection, setSelection] = useState(initial);
  const [problem, setProblem] = useState<StayProblem | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const requestId = useRef(newRequestId());

  const change = useCallback((field: keyof StaySelection, value: number) => {
    requestId.current = newRequestId();
    setSelection(current => ({ ...current, [field]: value }));
    setProblem(null);
  }, []);

  const submit = useCallback(async () => {
    if (submitting) return;
    if (selection.rooms > selection.adults + selection.children) {
      setProblem({ kind: 'guests' });
      return;
    }
    setSubmitting(true);
    setProblem(null);
    try {
      const quote = await bookingService.requestQuote({
        quoteRequestId: requestId.current,
        roomId: stay.roomId,
        platformId: stay.platformId,
        checkIn: stay.checkIn,
        checkOut: stay.checkOut,
        quantity: selection.rooms,
        adults: selection.adults,
        children: selection.children,
      });
      onQuoted(quote);
    } catch (cause) {
      setProblem(describe(cause));
      if (cause instanceof HttpError && cause.error.code === 'IDEMPOTENCY_CONFLICT') requestId.current = newRequestId();
    } finally {
      setSubmitting(false);
    }
  }, [onQuoted, selection, stay.checkIn, stay.checkOut, stay.roomId, stay.platformId, submitting]);

  return { selection, change, submit, submitting, problem };
}

function describe(cause: unknown): StayProblem {
  if (!(cause instanceof HttpError)) {
    return { kind: 'message', message: 'We couldn’t reach RoomScanner. Check your connection and try again.', retryable: true };
  }
  switch (cause.error.code) {
    case 'BOOKING_RULE_VIOLATED': {
      const rule = cause.error.fieldErrors?.find(item => item.field === 'ruleCode')?.message;
      const rules: Record<string, string> = {
        MAX_NIGHTS: 'Choose a shorter stay within the property’s maximum number of nights.',
        MIN_NIGHTS: 'Choose a longer stay to meet the property’s minimum number of nights.',
        MIN_LEAD_TIME: 'Choose a later check-in date to give the property enough notice.',
        MAX_LEAD_TIME: 'Choose a check-in date closer to today.',
        MAX_QUANTITY: 'Select fewer rooms to meet the property’s booking limit.',
        QUANTITY_EXCEEDS_GUESTS: ROOM_MESSAGE,
      };
      return { kind: 'message', message: rule ? rules[rule] ?? 'Booking rule: ' + rule : cause.error.message, retryable: false };
    }
    case 'QUANTITY_EXCEEDS_GUESTS': return { kind: 'guests' };
    case 'QUOTE_NOT_AVAILABLE': return { kind: 'unavailable' };
    case 'GUESTS_EXCEED_CAPACITY':
      return { kind: 'message', message: 'These rooms can’t fit your group. Add a room or choose another room.', retryable: false };
    case 'IDEMPOTENCY_CONFLICT':
      return { kind: 'message', message: 'Your selection changed while we were checking it. Request the quote again.', retryable: true };
  }
  if (cause.status === 503) {
    return { kind: 'message', message: 'The property can’t confirm a price right now. Try again in a moment.', retryable: true };
  }
  return { kind: 'message', message: cause.error.message || 'We couldn’t request a quote.', retryable: cause.error.retryable };
}
