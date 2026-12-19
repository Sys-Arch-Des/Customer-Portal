import { useState } from 'react';

const previewLength = 320;

/** Count Unicode code points so the preview never splits a surrogate pair. */
export function useReviewCard(comment: string | null) {
  const [expanded, setExpanded] = useState(false);
  const text = Array.from(comment ?? '');
  const canExpand = text.length > previewLength;
  return {
    expanded: canExpand && expanded,
    canExpand,
    body: canExpand && !expanded ? text.slice(0, previewLength).join('') + '…' : comment,
    toggle: () => setExpanded(value => !value),
  };
}
