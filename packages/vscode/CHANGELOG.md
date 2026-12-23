# Changelog

## 0.5.0 — 2026-12-23

- Analyze a diff where you are looking at it: a DiffSense button in the title bar of every diff editor, and **Analyze with DiffSense** in the context menu of changed files in Source Control (Git).
- "Get started with DiffSense" walkthrough. Its first step compares a bundled Selenium test change (new command "DiffSense: Try on a Sample Test Change") to show locator, wait and assertion changes with impact in a few seconds.

## 0.4.1 — 2026-12-11

- Security update: the bundled XML and Java parsers now use patched dependencies (`lodash-es` 4.18.1 for GHSA-r5fr-rjxr-66jc and GHSA-xxjr-mmjv-4gpg, `fast-xml-parser` 5.12.1). No behaviour changes.

## 0.4.0 — 2026-10-28

- "DiffSense: Explain Changes (AI)" explains the last comparison in plain language. It is opt-in, uses your own Anthropic or Gemini API key (`diffsense.ai.provider`; stored in secret storage; model via `diffsense.ai.model`), and sends only a compact list of the changes, not file contents. New command "Remove Stored AI API Key".

## 0.3.0 — 2026-10-13

- New command "DiffSense: Compare Files by Path": type or paste the source and destination paths (files or folders). Relative paths resolve against the workspace, `~` and quoted paths work, and each box validates that the path exists.
- Java test diffs are quieter and more useful: disabling a test no longer also lists its import and shows the skip reason; locators declared as page-object fields and `@FindBy` are reported as locator changes (position-based XPath is high impact, a sturdier strategy is low); import version bumps and anonymous-class bodies collapse into one change each.
- Folder and change-set summaries report identical changes across sibling files once.
- README leads with the Java test-impact workflow.

## 0.2.0 — 2026-10-06

- New command "DiffSense: Compare Folders" (also in the Explorer context menu for folders): pairs files by relative path, or also by unique file name (for example `target/classes` against `src/main/resources`), shows a Markdown summary and lets you open any changed file pair.
- New command "DiffSense: Format File" (also in the editor context menu for JSON, XML, YAML and EDIFACT files): re-indents the file, or splits EDIFACT into one segment per line. One undo step, not saved automatically; invalid files are reported and left untouched.
- EDIFACT (`.edi`, `.edifact`) files are now compared structurally, with element-level changes and impact estimates.

## 0.1.3 — 2026-09-26

- Marketplace page: added API-comparison and config-change images to the README
- API comparison panel: fixed the subtitle showing "text" as the format and listing the file names twice

## 0.1.2 — 2026-09-26

- Marketplace display name is now "DiffSense Semantic Compare" (the name "DiffSense" was already taken). No functional changes.

## 0.1.1 — 2026-09-26

- Marketplace page: hero image and refreshed README (no functional changes)

## 0.1.0 — 2026-09-26

First public release.

- Compare two files with VS Code's native diff plus a semantic summary panel (before/after labels, Swap sides)
- Structure-aware comparison for JSON, YAML and XML; Myers line diff for everything else
- Java semantic comparison: classes, fields, methods, signatures, annotations, imports, calls, conditions, exception handling
- Test-automation mode for Java: locator, wait, assertion and test-annotation changes, plus a labelled inferred Page Object hint; unchanged concerns are listed too
- Impact estimates (informational to critical) with a stated reason for each change
- API response comparison (expected vs actual, pass/fail) for raw HTTP, JSON envelopes and bare bodies
- Compare Clipboard, Compare Selected Text and Analyze Current Diff
- Ignore rules via `diffsense.*` settings or a workspace `.diffsense.json`
- Copy or export the summary as Markdown
- Fully local: no network access, no telemetry
