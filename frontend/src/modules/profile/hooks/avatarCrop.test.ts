import { describe, expect, it } from 'vitest';
import { CENTRED, cropSquare, moveCrop, zoomCrop } from './avatarCrop';
import { initials, longDate, residence } from './profileFormat';

const wide = { url: 'blob:wide', width: 400, height: 200 };

describe('avatar crop', () => {
  it('starts with the largest centred square', () => {
    expect(cropSquare(wide, CENTRED)).toEqual({ left: 100, top: 0, side: 200 });
    expect(cropSquare({ ...wide, width: 200, height: 600 }, CENTRED)).toEqual({ left: 0, top: 200, side: 200 });
  });

  it('moves the photo with the pointer and stops at its edges', () => {
    // Dragging the photo right shows more of its left side
    expect(cropSquare(wide, moveCrop(wide, CENTRED, 0.25, 0)).left).toBe(50);
    expect(cropSquare(wide, moveCrop(wide, CENTRED, 5, 5))).toEqual({ left: 0, top: 0, side: 200 });
    expect(cropSquare(wide, moveCrop(wide, CENTRED, -5, 0)).left).toBe(200);
  });

  it('zooms around the chosen place and keeps the square inside the photo', () => {
    expect(cropSquare(wide, zoomCrop(CENTRED, 2))).toEqual({ left: 150, top: 50, side: 100 });
    expect(zoomCrop(CENTRED, 99).zoom).toBe(3);
    expect(zoomCrop(CENTRED, 0).zoom).toBe(1);
  });
});

describe('profile text', () => {
  it('makes initials from the name, or from the email without one', () => {
    const email = 'guest@example.com';
    expect(initials({ displayName: 'An Nguyen', email })).toBe('AN');
    expect(initials({ displayName: ' Nguyễn Văn  Ân ', email })).toBe('NÂ');
    expect(initials({ displayName: 'Minh', email })).toBe('M');
    expect(initials({ displayName: null, email })).toBe('G');
  });

  it('writes the date of birth and the country in full', () => {
    expect(longDate('2000-06-15')).toBe('15 June 2000');
    expect(residence('VN')).toBe('Vietnam');
  });
});
