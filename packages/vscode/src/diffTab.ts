/** The two sides of a diff editor tab; generic over the URI type so this is testable without VS Code. */
export interface DiffSides<U> {
  original: U;
  modified: U;
}

/**
 * Picks the diff to analyze. A title-bar button passes the modified side's URI, which names the
 * diff whose button was clicked even when another editor group has focus; without one, the
 * active diff wins.
 */
export function pickDiff<U>(
  active: DiffSides<U> | undefined,
  all: DiffSides<U>[],
  clicked: U | undefined,
  key: (u: U) => string,
): DiffSides<U> | undefined {
  if (clicked !== undefined) {
    const k = key(clicked);
    if (active && key(active.modified) === k) return active;
    const match = all.find((d) => key(d.modified) === k);
    if (match) return match;
  }
  return active;
}
