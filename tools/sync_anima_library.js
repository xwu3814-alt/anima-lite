#!/usr/bin/env node
'use strict';
/**
 * sync_anima_library.js — 从 Anima 角色库导出快照（Java 课程项目只读它）。
 *
 * 读：
 *   <anima>/character-db/character_index.json
 *   <anima>/character-db/tools/char_loader.js  （读取 core/looks/hairstyles 并归类 tags）
 * 写：
 *   <out>/characters.json  （字段见 docs/角色库模块-功能说明与实现思路.md §1.3）
 *
 * 规则：
 *   - 只导 base 形态；
 *   - 只导 appearance / clothing + subject 这几个白名单字段；不导 chest / age / body / notes /
 *     _intel / preview / design 文字 / state；
 *   - 只读 Anima 库，不修改任何 Anima 文件。
 *
 * 用法：
 *   node tools/sync_anima_library.js
 *   node tools/sync_anima_library.js --anima="D:\AI\Anima" --out="data/library"
 *
 * 需要和 Anima 大项目在同一台机器上（脚本会 require Anima 的 char_loader，因此需要 Node）。
 */

const fs = require('fs');
const path = require('path');

function arg(name, def) {
  const prefix = '--' + name + '=';
  const hit = process.argv.find(a => a.startsWith(prefix));
  return hit ? hit.slice(prefix.length) : def;
}

const PROJECT_ROOT = path.resolve(__dirname, '..');
const ANIMA_ROOT = path.resolve(arg('anima', process.env.ANIMA_ROOT || 'D:/AI/Anima'));
const OUT_DIR = path.resolve(PROJECT_ROOT, arg('out', 'data/library'));
const CHAR_LOADER = path.join(ANIMA_ROOT, 'character-db', 'tools', 'char_loader.js');
const INDEX_FILE = path.join(ANIMA_ROOT, 'character-db', 'character_index.json');
const DATA_DIR = path.join(ANIMA_ROOT, 'character-db', 'data');

if (!fs.existsSync(CHAR_LOADER) || !fs.existsSync(INDEX_FILE)) {
  console.error('✗ 找不到 Anima 角色库：' + ANIMA_ROOT);
  console.error('  需要 character-db/tools/char_loader.js 和 character-db/character_index.json');
  console.error('  用法: node tools/sync_anima_library.js --anima="D:\\AI\\Anima"');
  process.exit(1);
}

const charLoader = require(CHAR_LOADER);
const index = JSON.parse(fs.readFileSync(INDEX_FILE, 'utf8'));
const indexByKey = new Map();
for (const c of (index.characters || [])) indexByKey.set(c.work + '/' + c.slug, c);

// ── 词表：按「词」匹配，避免子串误伤（braid 不能因为包含 bra 被扔）──────────────
const BLOCK_WORDS = new Set((
  'nude naked topless bottomless nipple nipples areola areolae breast breasts cleavage sideboob underboob ' +
  'pussy penis testicle testicles sex sexual intercourse vaginal anal oral fellatio handjob paizuri ' +
  'masturbation masturbate orgasm squirt cum semen ejaculation ejaculate bikini swimsuit lingerie underwear ' +
  'panties bra thong bondage bdsm gag ahegao rape dildo vibrator tentacle tentacles pregnant lactation pubic ' +
  'clitoris labia crotch upskirt see-through transparent lewd nsfw explicit corrupt corruption cumdump ' +
  'prostitute brothel orgy threesome bukkake deepthroat creampie pantyshot exposed exhibitionism ' +
  'garterbelt stockings'
).split(/\s+/).filter(Boolean));

function normWords(s) {
  return String(s || '').toLowerCase().split(/[_\s\-]+/).filter(Boolean);
}

function isUnsafe(text) {
  return normWords(text).some(w => BLOCK_WORDS.has(w));
}

function cleanTags(tags) {
  const out = [];
  const removed = [];
  for (const tag of (tags || [])) {
    if (!tag || typeof tag !== 'string') continue;
    if (isUnsafe(tag)) { removed.push(tag); continue; }
    const t = tag.trim();
    if (t && !out.includes(t)) out.push(t);
  }
  return { out, removed };
}

const SUBJECT_RE = /^(1girl|1boy|1other|solo)$/i;

function main() {
  const results = charLoader.searchCharacters('');
  const characters = [];
  const skipped = [];
  const stat = {
    candidates: results.length,
    exported: 0,
    skipped: 0,
    tagsRemoved: 0,
    looksRemoved: 0,
    morphsInIndex: 0,
  };

  for (const c of (index.characters || [])) stat.morphsInIndex += (c.forms || []).length;

  for (const r of results) {
    let loaded = null;
    try {
      loaded = charLoader.loadCharacter(r.character, { morph: 'base' });
    } catch (e) {
      skipped.push({ name: r.character, reason: 'load error: ' + e.message });
      continue;
    }
    if (!loaded || loaded.ambiguous) {
      skipped.push({ name: r.character, reason: 'ambiguous / not found' });
      stat.skipped++;
      continue;
    }
    // 用目录结构拿稳定 slug / work（index 的 slug 是目录名，core.character 可能是展示名）
    const rel = path.relative(DATA_DIR, loaded.baseDir).split(path.sep);
    const work = rel[0];
    const slug = rel[1];
    const meta = indexByKey.get(work + '/' + slug) || {};
    const core = (loaded._raw && loaded._raw.core) || {};
    const tc = loaded.tags_by_category || {};

    const looksDir = path.join(loaded.baseDir, 'looks');
    let lookNames = [];
    try {
      if (fs.existsSync(looksDir)) {
        // 与 char_loader 的默认选择保持同序：有 default 用 default，否则第一个
        lookNames = fs.readdirSync(looksDir).filter(f => f.endsWith('.yaml')).map(f => f.slice(0, -5)).sort();
      }
    } catch (e) { lookNames = []; }

    const defaultLook = lookNames.includes('default') ? 'default' : (lookNames[0] || null);
    if (defaultLook && isUnsafe(defaultLook)) {
      skipped.push({ name: slug, reason: 'default look 不可用: ' + defaultLook });
      stat.skipped++;
      stat.looksRemoved++;
      continue;
    }

    const app = cleanTags(tc.appearance || []);
    const clo = cleanTags(tc.clothing || []);
    stat.tagsRemoved += app.removed.length + clo.removed.length;

    // subject：char_loader 的 identity 里有 1girl 等；没有就按 gender 推
    let subjectTokens = (tc.identity || []).filter(t => SUBJECT_RE.test(t));
    if (!subjectTokens.some(t => /^1(girl|boy|other)$/i.test(t))) {
      const g = String((core.tags && core.tags.gender) || '').toLowerCase();
      subjectTokens.unshift(g === 'male' ? '1boy' : (g === 'other' ? '1other' : '1girl'));
    }
    const subject = Array.from(new Set([...subjectTokens, 'solo'])).join(', ');

    const id = `${work}/${slug}/${loaded.morph || 'base'}`;
    if (characters.some(x => x.id === id)) continue;

    const safeLooks = lookNames.filter(n => !isUnsafe(n));
    const nameEn = String(meta.name || core.character || slug).trim();
    const nameZh = String(meta.zh_name || core.name_zh || nameEn).trim();
    const workName = String(meta.work_name || work);
    const tags = [];
    for (const t of [subject.split(/,\s*/), app.out, clo.out].flat()) {
      if (t && !tags.includes(t)) tags.push(t);
    }

    characters.push({
      id,
      name: nameZh,
      nameEn,
      work,
      workName,
      morph: loaded.morph || 'base',
      trigger: loaded.trigger || '',
      subject,
      tagsByCategory: {
        appearance: app.out,
        clothing: clo.out,
      },
      tags,
      looks: safeLooks,
      source: 'anima',
      status: loaded.lifecycle || (meta.status || 'provisional'),
    });
  }

  characters.sort((a, b) => (a.work + '/' + a.nameEn).localeCompare(b.work + '/' + b.nameEn));
  stat.exported = characters.length;
  stat.skipped = skipped.length;

  const out = {
    schema: 'animlite.library.v1',
    meta: {
      generatedAt: new Date().toISOString(),
      sourceRoot: ANIMA_ROOT,
      sourceIndexGeneratedAt: index.meta && index.meta.generatedAt || null,
      sourceIndexVersion: index.meta && index.meta.version || null,
      indexTotal: index.meta && index.meta.total || null,
      formCount: stat.morphsInIndex,
      exportedCount: stat.exported,
      skippedCount: stat.skipped,
      tagsRemoved: stat.tagsRemoved,
      filterVersion: 'animlite-v1',
      rules: 'base morph only; appearance+clothing tags only; no previews/notes/design',
    },
    characters,
  };

  fs.mkdirSync(OUT_DIR, { recursive: true });
  const outFile = path.join(OUT_DIR, 'characters.json');
  fs.writeFileSync(outFile, JSON.stringify(out, null, 2) + '\n', 'utf8');

  console.log('✓ 角色库快照已导出');
  console.log('  Anima 根目录 : ' + ANIMA_ROOT);
  console.log('  快照文件     : ' + outFile);
  console.log('  角色         : ' + characters.length + ' / ' + results.length + ' 候选（base 形态）');
  console.log('  索引形态数   : ' + stat.morphsInIndex + '（第一版只导 base）');
  console.log('  未纳入标签   : ' + stat.tagsRemoved + ' 个；跳过角色 ' + stat.skipped + ' 个');
  if (skipped.length) {
    console.log('  跳过示例     : ' + skipped.slice(0, 5).map(x => x.name + '（' + x.reason + '）').join(' / '));
  }
}

main();
