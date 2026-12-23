#!/usr/bin/env node
'use strict';
/**
 * setup_extensions.js — AnimaLite 的 ComfyUI 扩展自检 / 安装小助手（Node 18+）。
 *
 * 默认只检查（不联网、不改文件）：
 *   node tools/setup_extensions.js --check
 * 安装（git clone 缺失的扩展，需联网）：
 *   node tools/setup_extensions.js --apply
 * 只看清单与官方链接：
 *   node tools/setup_extensions.js --list
 *
 * 参数：
 *   --comfy-root=<path>   ComfyUI 根目录（含 main.py 和 custom_nodes）。也可用 COMFYUI_ROOT
 *                         环境变量，或 data/settings.json 里的 comfyRoot。
 *   --only=<id,id>        只处理指定扩展 id
 *   --apply               缺失的扩展执行 git clone --depth 1
 *   --pin                 安装后 checkout 清单里的 testedCommit（复现用；需完整 commit 历史）
 *   --install-deps        用 python -m pip install -r 安装依赖（默认只打印命令）
 *   --python=<path>       指定 python 可执行文件（默认找 ComfyUI 同级的 python/python.exe 或 PATH 的 python）
 *   --json                机器可读输出（不配合 --apply 时用）
 *   --help
 *
 * 设计原则：官方来源（manifest 里的 repo）；不写凭据；模型文件不自动下载（体积大 / 许可各异），
 *           只打印官方来源链接让组员自行获取。
 */

const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const MANIFEST_FILE = path.join(__dirname, 'extensions.json');

function has(flag) {
  return process.argv.includes(flag);
}
function val(name, def) {
  const prefix = '--' + name + '=';
  const hit = process.argv.find(a => a.startsWith(prefix));
  return hit ? hit.slice(prefix.length) : def;
}

if (has('--help')) {
  console.log('用法: node tools/setup_extensions.js [--check|--apply|--list] [--comfy-root=...] [--only=id,id]');
  console.log('       [--pin] [--install-deps] [--python=...] [--json]');
  console.log('默认 = --check：只读检查扩展目录，不联网、不修改文件。');
  console.log('--apply：缺失扩展用 git clone --depth 1 <官方 repo>（会联网）。');
  process.exit(0);
}

let manifest;
try {
  manifest = JSON.parse(fs.readFileSync(MANIFEST_FILE, 'utf8'));
} catch (e) {
  console.error('✗ 读取 tools/extensions.json 失败：' + e.message);
  process.exit(1);
}

const jsonMode = has('--json');
const doApply = has('--apply');
const only = val('only', '').split(',').map(s => s.trim()).filter(Boolean);
const exts = (manifest.extensions || []).filter(e => !only.length || only.includes(e.id));

function looksLikeComfyRoot(dir) {
  try {
    return fs.statSync(path.join(dir, 'custom_nodes')).isDirectory() &&
      fs.existsSync(path.join(dir, 'main.py'));
  } catch (e) { return false; }
}

function findComfyRoot() {
  const candidates = [];
  const explicit = val('comfy-root', '');
  if (explicit) candidates.push(explicit);
  if (process.env.COMFYUI_ROOT) candidates.push(process.env.COMFYUI_ROOT);
  try {
    const settings = JSON.parse(fs.readFileSync(path.join(ROOT, 'data', 'settings.json'), 'utf8'));
    if (settings.comfyRoot) candidates.push(settings.comfyRoot);
  } catch (e) { /* settings.json 可选 */ }
  candidates.push('D:/comfyUI/ComfyUI-aki-v2/ComfyUI-aki-v2/ComfyUI');
  candidates.push('C:/ComfyUI');
  candidates.push('/ComfyUI');
  for (const c of candidates) {
    const abs = path.resolve(String(c));
    if (looksLikeComfyRoot(abs)) return abs;
  }
  return explicit ? path.resolve(explicit) : null;
}

function listManifest() {
  console.log('AnimaLite 依赖的 ComfyUI 扩展（官方来源）');
  console.log('（默认 --check 只做检查；--apply 才会 git clone）\n');
  for (const e of manifest.extensions || []) {
    console.log(`- ${e.name}  [${e.required ? '必需' : '可选'}]  id=${e.id}`);
    console.log(`    用途   : ${e.purpose}`);
    console.log(`    仓库   : ${e.repo}`);
    console.log(`    目标   : ${e.target}`);
    if (e.testNode) console.log(`    验证节点: ${e.testNode}`);
    if (e.testedCommit) console.log(`    测试提交: ${e.testedCommit}`);
  }
  console.log('\n模型来源（不自动下载）：');
  for (const m of manifest.modelSources || []) {
    console.log(`- ${m.name}: ${m.url}`);
    if (m.note) console.log(`    ${m.note}`);
  }
}

function git(args, cwd) {
  const r = spawnSync('git', args, { cwd, stdio: 'inherit' });
  return r.status === 0;
}

function findPython(comfyRoot) {
  const explicit = val('python', '');
  if (explicit) return explicit;
  if (comfyRoot) {
    const candidate = path.join(comfyRoot, '..', 'python', 'python.exe');
    if (fs.existsSync(candidate)) return candidate;
  }
  return process.platform === 'win32' ? 'python' : 'python3';
}

function main() {
  if (has('--list')) {
    listManifest();
    return 0;
  }

  const comfyRoot = findComfyRoot();
  if (!comfyRoot || !looksLikeComfyRoot(comfyRoot)) {
    console.error('✗ 找不到 ComfyUI 根目录（需要同时有 main.py 和 custom_nodes/）。');
    console.error('  请传 --comfy-root=<ComfyUI 根目录>，或设环境变量 COMFYUI_ROOT，');
    console.error('  或在 data/settings.json 里写 { "comfyRoot": "D:\\\\...\\\\ComfyUI" }。');
    if (jsonMode) {
      console.log(JSON.stringify({ ok: false, error: 'comfyRoot not found', extensions: [] }, null, 2));
    } else {
      console.log('\n官方来源：');
      for (const e of manifest.extensions || []) console.log('  ' + e.name + ': ' + e.repo);
    }
    return 1;
  }

  const rows = [];
  let failed = 0;
  for (const e of exts) {
    const target = path.join(comfyRoot, e.target);
    let installed = false;
    try { installed = fs.statSync(target).isDirectory(); } catch (err) { installed = false; }
    let commit = '';
    if (installed) {
      const r = spawnSync('git', ['-C', target, 'rev-parse', '--short', 'HEAD'], { encoding: 'utf8' });
      if (r.status === 0) commit = (r.stdout || '').trim();
    }
    const row = {
      id: e.id, name: e.name, required: !!e.required, repo: e.repo,
      target: e.target, testNode: e.testNode || '', installed, commit,
      status: installed ? 'installed' : 'missing',
    };

    if (!installed && doApply) {
      fs.mkdirSync(path.dirname(target), { recursive: true });
      console.log(`\n[安装] ${e.name} ← ${e.repo}`);
      const ok = git(['clone', '--depth', '1', e.repo, target]);
      if (ok && has('--pin') && e.testedCommit) {
        const fetched = git(['-C', target, 'fetch', '--depth', '1', 'origin', e.testedCommit]);
        if (fetched) git(['-C', target, 'checkout', 'FETCH_HEAD']);
      }
      if (ok) {
        row.installed = true;
        row.status = 'cloned';
        console.log(`  ✓ 已克隆到 ${target}`);
        const req = path.join(target, 'requirements.txt');
        if (fs.existsSync(req)) {
          if (has('--install-deps')) {
            const py = findPython(comfyRoot);
            console.log(`  [依赖] ${py} -m pip install -r ${req}`);
            const dep = spawnSync(py, ['-m', 'pip', 'install', '-r', req], { stdio: 'inherit' });
            if (dep.status !== 0) {
              row.status = 'cloned-deps-failed';
              failed++;
              console.log('  ✗ 依赖安装失败，请手动处理上面的 pip 输出。');
            }
          } else {
            console.log(`  · 依赖待安装：python -m pip install -r "${req}"（或加 --install-deps）`);
          }
        }
        console.log('  · 安装完请重启 ComfyUI。');
      } else {
        row.status = 'clone-failed';
        failed++;
        console.log(`  ✗ git clone 失败。手动执行: git clone ${e.repo} "${target}"`);
      }
    }
    rows.push(row);
  }

  if (jsonMode) {
    console.log(JSON.stringify({
      ok: failed === 0,
      comfyRoot,
      extensions: rows,
      modelSources: manifest.modelSources || [],
    }, null, 2));
    return failed ? 1 : 0;
  }

  console.log('ComfyUI 根目录: ' + comfyRoot);
  console.log('扩展状态：');
  for (const r of rows) {
    const icon = r.installed ? '✓' : (r.required ? '✗' : '·');
    console.log(`  ${icon} ${r.name}  ${r.installed ? '已安装' + (r.commit ? ' @' + r.commit : '') : '缺失'}` +
      `  [${r.required ? '必需' : '可选'}]`);
    if (!r.installed) console.log(`      获取: ${r.repo}   ->   ${path.join(comfyRoot, r.target)}`);
    if (r.testNode) console.log(`      验证节点: ${r.testNode}`);
  }
  if (failed) console.log('\n⚠ 有扩展安装失败，见上方提示。');

  const missing = rows.filter(r => !r.installed);
  if (missing.length) {
    console.log('\n安装：');
    console.log('  推荐（有 ComfyUI-Manager 时）：在 ComfyUI 界面 Manager → Install Custom Nodes 搜名字安装。');
    console.log('  本脚本：node tools/setup_extensions.js --apply --comfy-root="' + comfyRoot + '"');
    console.log('       （缺失项会 git clone --depth 1 到 custom_nodes；依赖会打印 pip 命令）');
  }
  console.log('\n模型来源（不自动下载）：');
  for (const m of manifest.modelSources || []) console.log(`  - ${m.name}: ${m.url}`);
  console.log('\n安装/更新后：重启 ComfyUI；可用 /object_info/<节点名> 验证（如 CFGZeroStar、FaceDetailer）。');
  return failed ? 1 : 0;
}

process.exitCode = main();
