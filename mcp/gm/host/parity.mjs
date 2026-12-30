// What the Agent SDK offers a host, against parity.toml, which holds one verdict for each name: `npm run parity`, after
// `npm ci`; part of the weekly look (contributing/architecture/claude-code-parity.md). It reads the newest published
// SDK, not the one installed here (`npm run parity -- <version>` reads another), and lists the names without a verdict
// and the verdicts whose name is gone, then the tools a mind goes without, each with its reason. It only reports: nothing runs it by itself, and nothing waits for it.
//
// The names come from the SDK's type declarations through the TypeScript compiler: a type may be spelled in several
// ways (a union of aliases, an intersection), and only the compiler says what is in it.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { parse } from 'smol-toml';
import { API, isStringLiteralType, isUnionType, ModuleKind, ScriptTarget, SymbolFlags } from 'typescript/sync';

const SDK = '@anthropic-ai/claude-agent-sdk';

/** The names of each kind that the SDK's declarations hold, by the section of parity.toml that judges them. */
export function names(file) {
  const api = new API();   // its process ends with this one
  const program = api.createProgram([file], { target: ScriptTarget.ESNext, module: ModuleKind.NodeNext, types: [], skipLibCheck: true });
  const { checker } = program.getProject();
  const exported = new Map(checker.getExportsOfModule(checker.getSymbolOfSourceFile(file)).map(s => [s.name, s]));
  const symbol = name => exported.get(name) ?? (() => { throw new Error(`parity: the SDK no longer exports ${name}; look where it went, then change parity.mjs`); })();
  const type = name => checker.getDeclaredTypeOfSymbol(symbol(name));
  const members = name => type(name).getProperties().map(s => s.name);
  // A readonly tuple of literals, as the SDK declares its lists.
  const list = name => checker.getTypeArguments(checker.getTypeOfSymbol(symbol(name))).map(t => t.value);
  const parts = t => (isUnionType(t) ? t.getTypes() : [t]);
  const literals = (t, field) => {
    const p = t.getProperty(field);
    return p ? parts(checker.getTypeOfSymbol(p)).filter(isStringLiteralType).map(v => v.value) : [];
  };
  return {
    setting: members('Settings'),
    option: members('Options'),
    query: [...symbol('Query').getMembers().values()].map(s => s.name),
    message: parts(type('SDKMessage')).flatMap(t => literals(t, 'type').flatMap(kind => {
      const subtypes = literals(t, 'subtype');
      return subtypes.length ? subtypes.map(s => `${kind}/${s}`) : [kind];
    })),
    user_field: members('SDKUserMessage'),
    hook: list('HOOK_EVENTS'),
    tool: list('BUILTIN_TOOL_NAMES'),
    agent_field: members('AgentDefinition'),
    mcp_field: members('McpHttpServerConfig'),
    function: [...exported.values()].filter(s => s.flags & SymbolFlags.Function).map(s => s.name),
  };
}

/** What differs between the SDK's names and the verdicts: `[kind, name]` each. */
export function compare(sdk, verdicts) {
  const missing = [], gone = [], twice = [];
  for (const [kind, found] of Object.entries(sdk)) {
    const judged = (verdicts[kind] ?? []).flatMap(v => v.names);
    const has = new Set(found), known = new Set(judged);
    missing.push(...[...has].filter(n => !known.has(n)).map(n => [kind, n]));
    gone.push(...[...known].filter(n => !has.has(n)).map(n => [kind, n]));
    twice.push(...judged.filter((n, i) => judged.indexOf(n) !== i).map(n => [kind, n]));
  }
  return { missing, gone, twice };
}

function download(wanted, dir) {
  if (!process.env.npm_execpath) throw new Error('parity: run it as `npm run parity`');
  const tgz = execFileSync(process.execPath, [process.env.npm_execpath, 'pack', '--silent', `${SDK}@${wanted}`], { cwd: dir, encoding: 'utf8' }).trim();
  execFileSync('tar', ['xzf', tgz], { cwd: dir });
  const pkg = path.join(dir, 'package');
  return { types: path.join(pkg, 'sdk.d.ts'), version: JSON.parse(fs.readFileSync(path.join(pkg, 'package.json'), 'utf8')).version };
}

if (import.meta.main ?? process.argv[1] === import.meta.filename) {
  const data = parse(fs.readFileSync(path.join(import.meta.dirname, 'parity.toml'), 'utf8'));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'parity-'));
  try {
    const { types, version } = download(process.argv[2] ?? 'latest', dir);
    const { setting: settings, ...sdk } = names(types);
    const { missing, gone, twice } = compare(sdk, data);
    // Settings need no verdict: an owner's pass through to a mind, but for those the host keeps (src/claude-code.ts). So
    // only the ones that came since the last look are listed.
    const known = new Set(version === data.sdk ? settings : names(download(data.sdk, fs.mkdtempSync(path.join(dir, 'last-'))).types).setting);
    const fresh = settings.filter(s => !known.has(s));
    const print = (title, rows) => { if (rows.length) console.log(`\n${title}\n${rows.map(([kind, n]) => `  ${kind}: ${n}`).join('\n')}`); };
    console.log(`Agent SDK ${version}; verdicts written for ${data.sdk}. ${Object.entries(sdk).map(([k, v]) => `${k} ${new Set(v).size}`).join(', ')}.`);
    if (version.localeCompare(data.sdk, undefined, { numeric: true }) < 0)
      console.log('This SDK is older than the verdicts: a name reported as gone may only have come later.');
    print('Without a verdict:', missing);
    print('No longer in the SDK (take the verdict out):', gone);
    print('Judged twice:', twice);
    // Judged, and still worth a look each week: a reason may have gone.
    console.log('\nTools Claude Code has and a mind does not get by itself:');
    for (const v of data.tool.filter(v => v.verdict !== 'on')) console.log(`  ${v.names.join(', ')}\n    ${v.verdict}: ${v.why}`);
    print(`Settings new since ${data.sdk}. An owner's reach a mind: does one open what the rights table does not give, or hold a secret? Then it goes into HOST_KEYS:`, fresh.map(s => ['setting', s]));
    if (!missing.length && !gone.length && !twice.length) console.log('Every name has its verdict.');
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}
