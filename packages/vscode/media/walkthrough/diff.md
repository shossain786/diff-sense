# Works on top of the diff you already use

DiffSense does not replace VS Code's diff editor. It adds a summary beside it.

- **Diff editor:** click the lightbulb in the editor title bar.
- **Source Control:** right-click a changed file → **Analyze with DiffSense**.
- **Command Palette:** `DiffSense: Analyze Current Diff`.

The summary lists each change with an impact estimate (low, medium, high), and for Java tests, what did *not* change.
