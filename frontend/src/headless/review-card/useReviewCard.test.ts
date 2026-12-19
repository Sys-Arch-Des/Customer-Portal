// @vitest-environment happy-dom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ReviewCardUI, useReviewCard } from './index';

let root: Root;
let card: ReturnType<typeof useReviewCard>;

function Probe({ comment }: { comment: string | null }) {
  card = useReviewCard(comment);
  return null;
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  vi.unstubAllGlobals();
});

it.each([null, '', 'a'.repeat(320)])('keeps short or absent comments intact', comment => {
  act(() => root.render(createElement(Probe, { comment })));
  expect(card.canExpand).toBe(false);
  expect(card.body).toBe(comment);
});

it('cuts after 320 characters and toggles the full comment in both directions', () => {
  const preview = 'a'.repeat(319) + '🌿';
  const comment = preview + 'b';
  act(() => root.render(createElement(Probe, { comment })));
  expect(card.canExpand).toBe(true);
  expect(card.body).toBe(preview + '…');
  act(() => card.toggle());
  expect(card.expanded).toBe(true);
  expect(card.body).toBe(comment);
  act(() => card.toggle());
  expect(card.expanded).toBe(false);
  expect(card.body).toBe(preview + '…');
});

it('renders a caller-supplied heading and classes with an accessible expansion button', () => {
  const comment = 'a'.repeat(321);
  act(() => root.render(createElement(ReviewCardUI, {
    title: 'Guest', createdAt: '2026-12-01', overall: 4, comment,
    headingLevel: 3, className: 'compact', classes: { comment: 'excerpt' },
  })));
  expect(document.querySelector('.compact h3')?.textContent).toBe('Guest');
  const button = document.querySelector('button')!;
  expect(button.getAttribute('aria-expanded')).toBe('false');
  act(() => button.click());
  expect(button.getAttribute('aria-expanded')).toBe('true');
  expect(document.querySelector('.excerpt')?.textContent).toBe(comment);
});
