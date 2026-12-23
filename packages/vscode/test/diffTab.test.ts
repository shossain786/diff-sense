import { describe, expect, it } from 'vitest';
import { pickDiff } from '../src/diffTab.js';

const id = (s: string) => s;
const a = { original: 'git:a', modified: 'file:a' };
const b = { original: 'git:b', modified: 'file:b' };

describe('pickDiff', () => {
  it('uses the active diff when nothing was clicked', () => {
    expect(pickDiff(a, [a, b], undefined, id)).toBe(a);
  });
  it('prefers the diff whose title-bar button was clicked', () => {
    expect(pickDiff(a, [a, b], 'file:b', id)).toBe(b);
  });
  it('keeps the active diff when it matches the click', () => {
    const twin = { original: 'git:other', modified: 'file:a' };
    expect(pickDiff(a, [twin, a], 'file:a', id)).toBe(a);
  });
  it('falls back to the active diff when the click matches no diff', () => {
    expect(pickDiff(a, [a], 'file:z', id)).toBe(a);
    expect(pickDiff(undefined, [], 'file:z', id)).toBeUndefined();
  });
});
