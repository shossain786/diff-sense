import * as vscode from 'vscode';
import {
  buildExplainPrompt,
  explainWithAnthropic,
  explainWithGemini,
  DEFAULT_MODEL,
  DEFAULT_GEMINI_MODEL,
  compare,
  compareChangeSet,
  pairDirectories,
  renderChangeSetMarkdown,
  detectFormat,
  formatContent,
  parseConfig,
  renderMarkdown,
  resolveOptions,
  type CompareOptions,
  type ChangeSetResult,
  type ComparisonResult,
  type DirFile,
  type DiffSenseConfig,
} from '@diffsense/core';
import { createHash, randomBytes } from 'node:crypto';
import { renderPanelHtml } from './html.js';
import { resolveTypedPath } from './paths.js';
import { pickDiff } from './diffTab.js';
import { statSync } from 'node:fs';

const SCHEME = 'diffsense';

/** In-memory documents for clipboard/selection comparisons (never written to disk). */
class VirtualDocs implements vscode.TextDocumentContentProvider {
  private docs = new Map<string, string>();
  private n = 0;
  provideTextDocumentContent(uri: vscode.Uri): string {
    return this.docs.get(uri.path) ?? '';
  }
  add(label: string, fileName: string, content: string): vscode.Uri {
    const path = `/${label}-${++this.n}/${fileName}`;
    this.docs.set(path, content);
    return vscode.Uri.from({ scheme: SCHEME, path });
  }
}

const virtualDocs = new VirtualDocs();
let panel: vscode.WebviewPanel | undefined;
let last: { result: ComparisonResult; left: vscode.Uri; right: vscode.Uri; forced: CompareOptions } | undefined;
let pendingSelection: { text: string; fileName: string } | undefined;

const fileName = (uri: vscode.Uri) => uri.path.split('/').pop() ?? uri.path;

async function loadConfig(): Promise<DiffSenseConfig> {
  const root = vscode.workspace.workspaceFolders?.[0]?.uri;
  if (!root) return {};
  const file = vscode.Uri.joinPath(root, '.diffsense.json');
  let text: string;
  try {
    text = new TextDecoder().decode(await vscode.workspace.fs.readFile(file));
  } catch {
    return {}; // no config file
  }
  const { config, errors } = parseConfig(text);
  if (errors.length > 0) {
    void vscode.window.showWarningMessage(`DiffSense: problems in .diffsense.json — ${errors[0]}`);
  }
  return config;
}

function settingsOptions(): CompareOptions {
  const c = vscode.workspace.getConfiguration('diffsense');
  const o: CompareOptions = {};
  for (const k of ['ignoreWhitespace', 'ignoreCase', 'ignoreArrayOrder', 'numericEquality', 'ignoreNamespaces', 'ignoreXmlDeclaration', 'ignoreExtraFields'] as const) {
    if (c.get<boolean>(k)) o[k] = true;
  }
  const qa = c.get<string>('qaMode');
  if (qa === 'on') o.qaMode = true;
  else if (qa === 'off') o.qaMode = false;
  for (const k of ['ignorePaths', 'ignoreAttributes', 'ignoreHeaders'] as const) {
    const v = c.get<string[]>(k) ?? [];
    if (v.length > 0) o[k] = v;
  }
  return o;
}

async function readText(uri: vscode.Uri): Promise<string> {
  if (uri.scheme === 'file') {
    const max = (vscode.workspace.getConfiguration('diffsense').get<number>('maxFileSizeMB') ?? 10) * 1024 * 1024;
    const { size } = await vscode.workspace.fs.stat(uri);
    if (size > max) throw new Error(`${fileName(uri)} is larger than the ${max / 1048576} MB limit (diffsense.maxFileSizeMB)`);
  }
  try {
    return (await vscode.workspace.openTextDocument(uri)).getText();
  } catch {
    throw new Error(`${fileName(uri)} cannot be read as text`);
  }
}

async function analyze(left: vscode.Uri, right: vscode.Uri, openDiff: boolean, forced: CompareOptions = {}): Promise<void> {
  try {
    await vscode.window.withProgress(
      { location: vscode.ProgressLocation.Notification, title: 'DiffSense: analyzing…' },
      async () => {
        const [a, b] = await Promise.all([readText(left), readText(right)]);
        // Workspace file config wins over user settings; both are local-only.
        const format = forced.format ?? detectFormat(fileName(left));
        const options = { ...settingsOptions(), ...resolveOptions(await loadConfig(), format), ...forced };
        const result = compare({ name: fileName(left), content: a }, { name: fileName(right), content: b }, options);
        last = { result, left, right, forced };
        if (openDiff) await openNativeDiff();
        showPanel(result);
      },
    );
  } catch (e) {
    void vscode.window.showErrorMessage(`DiffSense: ${(e as Error).message}`);
  }
}

async function openNativeDiff(): Promise<void> {
  if (!last) return;
  await vscode.commands.executeCommand(
    'vscode.diff',
    last.left,
    last.right,
    `${fileName(last.left)} ↔ ${fileName(last.right)}`,
    { preview: true },
  );
}

function showPanel(result: ComparisonResult): void {
  if (!panel) {
    panel = vscode.window.createWebviewPanel('diffsense.summary', 'DiffSense', { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true }, { enableScripts: true });
    panel.onDidDispose(() => (panel = undefined));
    panel.webview.onDidReceiveMessage(onPanelMessage);
  } else panel.reveal(undefined, true);
  panel.title = `DiffSense: ${fileName(vscode.Uri.file(result.left))} ↔ ${fileName(vscode.Uri.file(result.right))}`;
  panel.webview.html = renderPanelHtml(result, randomBytes(16).toString('hex'), panel.webview.cspSource);
}

async function onPanelMessage(msg: { cmd?: string }): Promise<void> {
  if (!last) return;
  if (msg.cmd === 'openDiff') await openNativeDiff();
  else if (msg.cmd === 'swap') await analyze(last.right, last.left, true, last.forced);
  else if (msg.cmd === 'copyMarkdown') {
    await vscode.env.clipboard.writeText(renderMarkdown(last.result));
    void vscode.window.setStatusBarMessage('DiffSense: summary copied as Markdown', 3000);
  } else if (msg.cmd === 'exportMarkdown') {
    const dir = vscode.workspace.workspaceFolders?.[0]?.uri ?? vscode.Uri.file(process.cwd());
    const target = await vscode.window.showSaveDialog({
      defaultUri: vscode.Uri.joinPath(dir, 'diffsense-summary.md'),
      filters: { Markdown: ['md'] },
    });
    if (target) {
      await vscode.workspace.fs.writeFile(target, new TextEncoder().encode(renderMarkdown(last.result)));
      void vscode.window.showInformationMessage(`DiffSense: saved ${fileName(target)}`);
    }
  }
}

async function pickFile(title: string, near?: vscode.Uri): Promise<vscode.Uri | undefined> {
  const picked = await vscode.window.showOpenDialog({
    canSelectMany: false,
    openLabel: 'Compare',
    title,
    defaultUri: near ? vscode.Uri.joinPath(near, '..') : undefined,
  });
  return picked?.[0];
}

async function compareFiles(clicked?: vscode.Uri, selected?: vscode.Uri[], forced: CompareOptions = {}): Promise<void> {
  if (selected && selected.length === 2) return analyze(selected[0]!, selected[1]!, true, forced);
  const left = clicked ?? vscode.window.activeTextEditor?.document.uri ?? (await pickFile('Select the first file'));
  if (!left) return;
  const right = await pickFile(`Compare ${fileName(left)} with…`, left);
  if (right) await analyze(left, right, true, forced);
}

/** Compares two files (or two folders) whose paths are typed or pasted; relative paths resolve against the workspace. */
async function compareByPath(): Promise<void> {
  const active = vscode.window.activeTextEditor?.document.uri;
  const baseDir =
    vscode.workspace.workspaceFolders?.[0]?.uri.fsPath ??
    (active?.scheme === 'file' ? vscode.Uri.joinPath(active, '..').fsPath : process.cwd());
  const kindOf = (typed: string): 'file' | 'dir' | string => {
    const p = resolveTypedPath(typed, baseDir);
    if (!p) return 'Enter a path.';
    try {
      const st = statSync(p);
      return st.isDirectory() ? 'dir' : 'file';
    } catch {
      return `Not found: ${p}`;
    }
  };
  const ask = async (title: string, prompt: string, value?: string): Promise<string | undefined> =>
    vscode.window.showInputBox({
      title,
      prompt,
      value,
      ignoreFocusOut: true,
      placeHolder: 'e.g. samples/config-a.json, ~/Downloads/a.json or /abs/path/a.json',
      validateInput: (v) => {
        const k = kindOf(v);
        return k === 'file' || k === 'dir' ? undefined : k;
      },
    });

  const first = await ask('DiffSense: Compare by path (1/2)', 'Source (before) file or folder', active?.scheme === 'file' ? active.fsPath : undefined);
  if (first === undefined) return;
  const second = await ask('DiffSense: Compare by path (2/2)', 'Destination (after) file or folder');
  if (second === undefined) return;

  const left = vscode.Uri.file(resolveTypedPath(first, baseDir)!);
  const right = vscode.Uri.file(resolveTypedPath(second, baseDir)!);
  const [lk, rk] = [kindOf(first), kindOf(second)];
  if (lk !== rk) return void vscode.window.showErrorMessage('DiffSense: compare two files or two folders, not one of each.');
  if (lk === 'dir') return compareFolders(undefined, [left, right]);
  await analyze(left, right, true);
}

/** Expected (current file) vs actual (picked file), reported as pass/fail. */
const compareApiResponses = (clicked?: vscode.Uri, selected?: vscode.Uri[]) =>
  compareFiles(clicked, selected, { format: 'api' });

async function compareClipboard(): Promise<void> {
  const editor = vscode.window.activeTextEditor;
  if (!editor) return void vscode.window.showInformationMessage('DiffSense: open a file to compare with the clipboard.');
  const clip = await vscode.env.clipboard.readText();
  const name = fileName(editor.document.uri);
  const left = editor.selection.isEmpty
    ? editor.document.uri
    : virtualDocs.add('selection', name, editor.document.getText(editor.selection));
  await analyze(left, virtualDocs.add('clipboard', name, clip), true);
}

async function compareSelection(): Promise<void> {
  const editor = vscode.window.activeTextEditor;
  if (!editor || editor.selection.isEmpty) {
    return void vscode.window.showInformationMessage('DiffSense: select some text first.');
  }
  const text = editor.document.getText(editor.selection);
  const name = fileName(editor.document.uri);
  if (!pendingSelection) {
    pendingSelection = { text, fileName: name };
    void vscode.window.setStatusBarMessage('DiffSense: first selection saved — select the second and run again', 6000);
    return;
  }
  const first = pendingSelection;
  pendingSelection = undefined;
  await analyze(
    virtualDocs.add('selection-a', first.fileName, first.text),
    virtualDocs.add('selection-b', name, text),
    true,
  );
}

async function analyzeCurrentDiff(clicked?: unknown): Promise<void> {
  const asDiff = (input: unknown) => (input instanceof vscode.TabInputTextDiff ? input : undefined);
  const all = vscode.window.tabGroups.all.flatMap((g) => g.tabs.map((t) => asDiff(t.input)).filter((d): d is vscode.TabInputTextDiff => d !== undefined));
  const diff = pickDiff(
    asDiff(vscode.window.tabGroups.activeTabGroup.activeTab?.input),
    all,
    clicked instanceof vscode.Uri ? clicked : undefined,
    (u) => u.toString(),
  );
  if (diff) return analyze(diff.original, diff.modified, false);
  void vscode.window.showInformationMessage('DiffSense: open a diff editor first (or use "Compare Files").');
}

/** Source Control: opens the change's diff through the Git extension, then analyzes it. */
async function analyzeScmChange(...states: unknown[]): Promise<void> {
  const state = states.find((s): s is vscode.SourceControlResourceState => !!s && typeof s === 'object' && 'resourceUri' in s);
  if (!state) return analyzeCurrentDiff();
  await vscode.commands.executeCommand('git.openChange', state);
  const input = vscode.window.tabGroups.activeTabGroup.activeTab?.input;
  if (input instanceof vscode.TabInputTextDiff) return analyze(input.original, input.modified, false);
  void vscode.window.showInformationMessage(`DiffSense: ${fileName(state.resourceUri)} has no earlier version to compare with (new or untracked file).`);
}

/** Walkthrough: compares the bundled Selenium test pair so the first run shows what DiffSense adds. */
async function openSample(context: vscode.ExtensionContext): Promise<void> {
  const dir = vscode.Uri.joinPath(context.extensionUri, 'media', 'samples');
  await analyze(vscode.Uri.joinPath(dir, 'LoginTestOld.java'), vscode.Uri.joinPath(dir, 'LoginTestNew.java'), true);
}

/** Reformats a file in the editor (one undo step): indented JSON/XML/YAML, or one EDIFACT segment per line. */
async function formatFile(clicked?: vscode.Uri): Promise<void> {
  try {
    const doc = await vscode.workspace.openTextDocument(clicked ?? vscode.window.activeTextEditor?.document.uri ?? (() => { throw new Error('open a file to format first'); })());
    const editor = vscode.window.visibleTextEditors.find((e) => e.document === doc);
    const tab = editor?.options.tabSize;
    const formatted = formatContent({ name: fileName(doc.uri), content: doc.getText() }, { indent: typeof tab === 'number' && tab > 0 ? tab : 2 });
    if (formatted === doc.getText()) return void vscode.window.setStatusBarMessage('DiffSense: already formatted', 3000);
    const edit = new vscode.WorkspaceEdit();
    edit.replace(doc.uri, new vscode.Range(doc.positionAt(0), doc.positionAt(doc.getText().length)), formatted);
    await vscode.workspace.applyEdit(edit);
    if (!editor) await vscode.window.showTextDocument(doc, { preview: false });
    void vscode.window.setStatusBarMessage(`DiffSense: formatted ${fileName(doc.uri)} (not saved)`, 4000);
  } catch (e) {
    void vscode.window.showErrorMessage(`DiffSense: ${(e as Error).message}`);
  }
}

const MAX_DIR_FILES = 5000;
const MAX_TEXT_BYTES = 10 * 1024 * 1024;

/** Reads every file under [root] (skipping .git and node_modules) through VS Code's file system API. */
async function readFolder(root: vscode.Uri): Promise<DirFile[]> {
  const out: DirFile[] = [];
  const walk = async (dir: vscode.Uri, rel: string): Promise<void> => {
    for (const [name, type] of await vscode.workspace.fs.readDirectory(dir)) {
      const path = rel === '' ? name : `${rel}/${name}`;
      const uri = vscode.Uri.joinPath(dir, name);
      if (type & vscode.FileType.Directory) {
        if (name !== '.git' && name !== 'node_modules') await walk(uri, path);
      } else if (type & vscode.FileType.File) {
        if (out.length >= MAX_DIR_FILES) throw new Error(`${fileName(root)} has more than ${MAX_DIR_FILES} files; compare a smaller folder`);
        const bytes = await vscode.workspace.fs.readFile(uri);
        const binary = bytes.length > MAX_TEXT_BYTES || bytes.subarray(0, 8000).includes(0);
        out.push({
          path,
          binary,
          content: binary ? undefined : new TextDecoder().decode(bytes),
          signature: createHash('sha1').update(bytes).digest('hex'),
        });
      }
    }
  };
  await walk(root, '');
  return out;
}

async function pickFolder(title: string, near?: vscode.Uri): Promise<vscode.Uri | undefined> {
  const picked = await vscode.window.showOpenDialog({
    canSelectFiles: false,
    canSelectFolders: true,
    canSelectMany: false,
    openLabel: 'Compare',
    title,
    defaultUri: near ? vscode.Uri.joinPath(near, '..') : undefined,
  });
  return picked?.[0];
}

/** Summarizes two folders (left is "before", right is "after"), then lets you open any changed file pair. */
async function compareFolders(clicked?: vscode.Uri, selected?: vscode.Uri[]): Promise<void> {
  try {
    const folders = selected && selected.length === 2 ? selected : undefined;
    const left = folders?.[0] ?? clicked ?? (await pickFolder('Select the first folder'));
    if (!left) return;
    const right = folders?.[1] ?? (await pickFolder(`Compare ${fileName(left)} with…`, left));
    if (!right) return;
    const matchByName = (await vscode.window.showQuickPick(
      [
        { label: 'Match by relative path', description: 'a/b.json with a/b.json', byName: false },
        { label: 'Also match by file name', description: 'e.g. target/classes/app.json with src/main/resources/app.json', byName: true },
      ],
      { title: 'How should files be paired?' },
    ));
    if (!matchByName) return;

    const result = await vscode.window.withProgress(
      { location: vscode.ProgressLocation.Notification, title: 'DiffSense: comparing folders…' },
      async () => {
        const [a, b] = [await readFolder(left), await readFolder(right)];
        const paired = pairDirectories(a, b, { match: matchByName.byName ? 'name' : 'path' });
        const config = await loadConfig();
        const merged: DiffSenseConfig = { ...config, defaults: { ...settingsOptions(), ...config.defaults } };
        return { set: compareChangeSet(paired.entries, merged, `${left.fsPath} ↔ ${right.fsPath}`), identical: paired.identical };
      },
    );
    await showFolderSummary(result.set, result.identical, left, right);
  } catch (e) {
    void vscode.window.showErrorMessage(`DiffSense: ${(e as Error).message}`);
  }
}

async function showFolderSummary(set: ChangeSetResult, identical: number, left: vscode.Uri, right: vscode.Uri): Promise<void> {
  const md = `${renderChangeSetMarkdown(set)}\n${identical} identical file${identical === 1 ? '' : 's'} not shown.\n`;
  const doc = await vscode.workspace.openTextDocument({ language: 'markdown', content: md });
  await vscode.window.showTextDocument(doc, { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true, preview: true });
  if (set.files.length === 0) return void vscode.window.showInformationMessage('DiffSense: the folders have no differences.');

  const rank = (i?: string) => ['informational', 'low', 'medium', 'high', 'critical'].indexOf(i ?? '');
  const items = [...set.files]
    .sort((x, y) => rank(y.impact) - rank(x.impact) || x.path.localeCompare(y.path))
    .map((f) => ({
      label: f.path,
      description: `${f.status}${f.impact && f.impact !== 'informational' ? ` · ${f.impact}` : ''}`,
      file: f,
    }));
  const pick = await vscode.window.showQuickPick(items, { title: `${set.stats.files} changed — open a file pair`, placeHolder: 'Pick a file to open its comparison' });
  if (!pick) return;
  const f = pick.file;
  const leftFile = vscode.Uri.joinPath(left, f.oldPath ?? f.path);
  const rightFile = vscode.Uri.joinPath(right, f.path);
  if (f.status === 'added') await vscode.window.showTextDocument(rightFile);
  else if (f.status === 'deleted') await vscode.window.showTextDocument(leftFile);
  else await analyze(leftFile, rightFile, true);
}

const KEY_SECRETS = { anthropic: 'diffsense.anthropicApiKey', gemini: 'diffsense.geminiApiKey' } as const;

/**
 * Explains the last comparison with AI. Opt-in: nothing is sent until the user runs this
 * command, and only a compact list of the changes (not file contents) leaves the machine.
 */
async function explainChanges(context: vscode.ExtensionContext): Promise<void> {
  if (!last) {
    void vscode.window.showInformationMessage('DiffSense: run a comparison first (Compare Files or Analyze Current Diff), then Explain Changes.');
    return;
  }
  const { result } = last;
  if (result.changes.every((c) => c.kind === 'unchanged')) {
    void vscode.window.showInformationMessage('DiffSense: no differences to explain.');
    return;
  }
  const cfg = vscode.workspace.getConfiguration('diffsense');
  const provider = cfg.get<string>('ai.provider') === 'gemini' ? 'gemini' : 'anthropic';
  const label = provider === 'gemini' ? 'Gemini' : 'Anthropic';
  const secret = KEY_SECRETS[provider];
  let apiKey = await context.secrets.get(secret);
  if (!apiKey) {
    apiKey = (await vscode.window.showInputBox({
      title: `DiffSense: ${label} API key`,
      prompt: `Stored in VS Code secret storage. Explanations send a compact list of the changes (not whole files) to the ${label} API.`,
      password: true,
      ignoreFocusOut: true,
    }))?.trim();
    if (!apiKey) return;
  }
  try {
    const model = cfg.get<string>('ai.model') || (provider === 'gemini' ? DEFAULT_GEMINI_MODEL : DEFAULT_MODEL);
    const ask = provider === 'gemini' ? explainWithGemini : explainWithAnthropic;
    const text = await vscode.window.withProgress(
      { location: vscode.ProgressLocation.Notification, title: 'DiffSense: asking AI to explain…' },
      () => ask(buildExplainPrompt(result), { apiKey, model }),
    );
    await context.secrets.store(secret, apiKey); // only keep a key that worked
    const doc = await vscode.workspace.openTextDocument({
      language: 'markdown',
      content: `# AI explanation\n\n*${fileName(vscode.Uri.file(result.left))} ↔ ${fileName(vscode.Uri.file(result.right))} — generated by ${model}; may be wrong. The deterministic summary is the source of truth.*\n\n${text}\n`,
    });
    await vscode.window.showTextDocument(doc, { viewColumn: vscode.ViewColumn.Beside, preview: true });
  } catch (e) {
    const msg = (e as Error).message;
    if (/\b(401|403)\b/.test(msg)) await context.secrets.delete(secret);
    void vscode.window.showErrorMessage(`DiffSense: ${msg}`);
  }
}

export function activate(context: vscode.ExtensionContext): void {
  context.subscriptions.push(
    vscode.workspace.registerTextDocumentContentProvider(SCHEME, virtualDocs),
    vscode.commands.registerCommand('diffsense.compareFiles', (u?: vscode.Uri, s?: vscode.Uri[]) => compareFiles(u, s)),
    vscode.commands.registerCommand('diffsense.compareByPath', compareByPath),
    vscode.commands.registerCommand('diffsense.compareFolders', (u?: vscode.Uri, sel?: vscode.Uri[]) => compareFolders(u, sel)),
    vscode.commands.registerCommand('diffsense.compareApiResponses', compareApiResponses),
    vscode.commands.registerCommand('diffsense.compareClipboard', compareClipboard),
    vscode.commands.registerCommand('diffsense.compareSelection', compareSelection),
    vscode.commands.registerCommand('diffsense.formatFile', formatFile),
    vscode.commands.registerCommand('diffsense.analyzeCurrentDiff', analyzeCurrentDiff),
    vscode.commands.registerCommand('diffsense.analyzeScmChange', analyzeScmChange),
    vscode.commands.registerCommand('diffsense.openSample', () => openSample(context)),
    vscode.commands.registerCommand('diffsense.explainChanges', () => explainChanges(context)),
    vscode.commands.registerCommand('diffsense.clearApiKey', async () => {
      for (const k of Object.values(KEY_SECRETS)) await context.secrets.delete(k);
      void vscode.window.showInformationMessage('DiffSense: stored API key removed.');
    }),
  );
}

export function deactivate(): void {}
