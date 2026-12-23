#!/usr/bin/env node
'use strict';
/**
 * sync_prompt_library.js — 从 Anima 的校准译名表导出 AnimaLite「本地提示词库」的种子。
 *
 * 读：
 *   <anima>/calibration/reference/translations.json
 * 写：
 *   <out>/seed.json      纯净种子（builtin；所有 favorite=false，可随时重新生成）
 *   <out>/library.json   工作副本；仅当它不存在或指定 --replace-library 时才用种子覆盖
 *
 * 生成规则集中在本文件的词表与分类映射里；种子可随时重新生成。
 *
 * 用法：
 *   node tools/sync_prompt_library.js
 *   node tools/sync_prompt_library.js --anima="D:/AI/Anima" --out="data/prompt_library"
 *   node tools/sync_prompt_library.js --replace-library
 *
 * 依赖：Node 18+，只用内置模块。全部输出文件为 UTF-8（无 BOM）。
 */

const fs = require('fs');
const path = require('path');

function arg(name, def) {
  const prefix = '--' + name + '=';
  const hit = process.argv.find(a => a.startsWith(prefix));
  return hit ? hit.slice(prefix.length) : def;
}

if (process.argv.includes('--help') || process.argv.includes('-h')) {
  console.log([
    '用法: node tools/sync_prompt_library.js [选项]',
    '  --anima=<目录>       Anima 项目根目录（默认取环境变量 ANIMA_ROOT，否则 D:/AI/Anima）',
    '  --out=<目录>        输出目录（相对项目根；默认 data/prompt_library）',
    '  --replace-library   同时用新种子覆盖 library.json（默认保留已有工作副本）',
  ].join('\n'));
  process.exit(0);
}

const PROJECT_ROOT = path.resolve(__dirname, '..');
const ANIMA_ROOT = path.resolve(arg('anima', process.env.ANIMA_ROOT || 'D:/AI/Anima'));
const OUT_DIR = path.resolve(PROJECT_ROOT, arg('out', 'data/prompt_library'));
const TRANSLATIONS_FILE = path.join(ANIMA_ROOT, 'calibration', 'reference', 'translations.json');
const REPLACE_LIBRARY = process.argv.includes('--replace-library');
const SCHEMA = 'animlite.promptlib.v1';

if (!fs.existsSync(TRANSLATIONS_FILE)) {
  console.error('[FAIL] 找不到 Anima 译名表：' + TRANSLATIONS_FILE);
  console.error('       需要 <anima>/calibration/reference/translations.json');
  console.error('       用法: node tools/sync_prompt_library.js --anima="D:/AI/Anima"');
  process.exit(1);
}

// ── 分类（id + 中文显示名 + 排序）────────────────────────────────────────────
const CATEGORIES = [
  { id: 'appearance', name: '外观', order: 1 },
  { id: 'clothing', name: '服装', order: 2 },
  { id: 'action', name: '动作', order: 3 },
  { id: 'expression', name: '表情', order: 4 },
  { id: 'composition', name: '构图', order: 5 },
  { id: 'lighting', name: '光影', order: 6 },
  { id: 'scene', name: '场景', order: 7 },
  { id: 'style', name: '风格', order: 8 },
  { id: 'prop', name: '道具', order: 9 },
  { id: 'other', name: '其他', order: 99 },
];

// ── 词表：与 tools/sync_anima_library.js 保持同一套 ──
const BASE_BLOCK_WORDS = new Set((
  'nude naked topless bottomless nipple nipples areola areolae breast breasts cleavage sideboob underboob ' +
  'pussy penis testicle testicles sex sexual intercourse vaginal anal oral fellatio handjob paizuri ' +
  'masturbation masturbate orgasm squirt cum semen ejaculation ejaculate bikini swimsuit lingerie underwear ' +
  'panties bra thong bondage bdsm gag ahegao rape dildo vibrator tentacle tentacles pregnant lactation pubic ' +
  'clitoris labia crotch upskirt see-through transparent lewd nsfw explicit corrupt corruption cumdump ' +
  'prostitute brothel orgy threesome bukkake deepthroat creampie pantyshot exposed exhibitionism ' +
  'garterbelt stockings'
).split(/\s+/).filter(Boolean));

// 补充的英文词（与 Java 侧保持同步）
const EXTRA_BLOCK_WORDS = (
  'sexually erotic porn pornography hentai r18 r18g sexy loli lolicon shota futanari futa'
).split(/\s+/).filter(Boolean);

const BLOCK_WORDS = new Set([...BASE_BLOCK_WORDS, ...EXTRA_BLOCK_WORDS]);
const BLOCK_PHRASES = ['see through'];

// 中文词表（按子串匹配）
const BLOCK_ZH = [
  '裸体', '裸露', '裸照', '露点', '走光', '色情', '情色', '做爱', '性交', '性行为',
  '口交', '肛交', '自慰', '手淫', '射精', '精液', '淫荡', '淫乱', '淫秽',
  '乳头', '阴部', '阴道', '阴茎', '睾丸', '乳沟', '内衣', '内裤', '胸罩',
  '比基尼', '泳装', '泳衣', '丝袜', '情趣', '强奸', '轮奸', '调教', '性虐',
  '恋童', '幼女', '萝莉', '成人内容', '黄色网站',
];

// 仅在种子导出时使用：译名不纳入种子的词
const SEED_EXTRA_BLOCK_WORDS = [
  'moaning', 'teasing', 'aroused', 'afterglow', 'fucked', 'torogao', 'ohogao',
  'seductive', 'backboob', 'breastfeeding',
];
const SEED_EXTRA_BLOCK_ZH = ['性唤起', '事后余韵', '被操', '高潮脸', '性快感', '诱惑的微笑', '挑逗'];
const BODY_SKIP = new Set([
  'backboob', 'breastfeeding', 'flat', 'small', 'medium', 'large', 'huge', 'gigantic',
  'adult', 'teen', 'mature', 'old', 'child',
]);

function normWords(text) {
  return String(text == null ? '' : text).toLowerCase().split(/[_\s\-]+/).filter(Boolean);
}

/** 与 SafetyGuard.check(String) 等价的词表检查，返回命中的词（空数组 = 通过）。 */
function safetyHits(text) {
  if (text == null || !String(text).trim()) return [];
  const raw = String(text);
  const hits = new Set();
  const normal = raw.toLowerCase().replace(/_/g, ' ').replace(/-/g, ' ');
  const tokens = normal.split(/[^a-z0-9]+/).filter(Boolean);
  for (const token of tokens) {
    if (BLOCK_WORDS.has(token)) {
      hits.add(token);
    } else if (token.length > 3 && token.endsWith('s') && BLOCK_WORDS.has(token.slice(0, -1))) {
      hits.add(token);
    }
  }
  const padded = ' ' + tokens.join(' ') + ' ';
  for (const phrase of BLOCK_PHRASES) {
    if (padded.includes(' ' + phrase + ' ')) hits.add(phrase);
  }
  for (const zh of BLOCK_ZH) {
    if (raw.includes(zh)) hits.add(zh);
  }
  for (const word of SEED_EXTRA_BLOCK_WORDS) {
    if (tokens.includes(word)) hits.add('seed:' + word);
  }
  for (const zh of SEED_EXTRA_BLOCK_ZH) {
    if (raw.includes(zh)) hits.add('seed:' + zh);
  }
  return [...hits];
}

function termSafetyHits(term) {
  const hits = [];
  for (const text of [term.tag, term.zh, ...(term.aliases || []), term.description, term.example]) {
    hits.push(...safetyHits(text));
  }
  return [...new Set(hits)];
}

// ── tag 规范化（与 PromptLibraryService.normalizeTag 保持一致）────────────────
function toHalfWidth(text) {
  return String(text == null ? '' : text)
    .replace(/[\uFF01-\uFF5E]/g, ch => String.fromCharCode(ch.charCodeAt(0) - 0xFEE0))
    .replace(/\u3000|\u00A0/g, ' ');
}

function normalizeTag(raw) {
  return toHalfWidth(raw)
    .trim()
    .toLowerCase()
    .replace(/\s+/g, '_')
    .replace(/_+/g, '_')
    .replace(/^_+|_+$/g, '');
}

function isValidTag(tag) {
  // 小写字母/数字开头，可含下划线、连字符，以及 Danbooru 的结尾括号消歧，如 infection_monitor_(arknights)
  return /^[a-z0-9][a-z0-9_-]*(\([a-z0-9_-]+\))?$/.test(tag) && /[a-z]/.test(tag);
}

function cleanZh(value) {
  return String(value == null ? '' : value).replace(/\s+/g, ' ').trim();
}

// ── 源分类 → 本库分类；age 整类不映射（丢弃）──────────────────────────────────
const SOURCE_CATEGORY_MAP = {
  hair: 'appearance',
  race: 'appearance',
  body: 'appearance',
  ears: 'appearance',
  eyes: 'appearance',
  clothing: 'clothing',
  expression: 'expression',
  skin: 'appearance',
  feat: 'appearance',
  hairstyle: 'appearance',
  face: 'appearance',
};

// ── 常见同义中文别名（只用于搜索，不进 prompt）─────────────────────────────────
// 仅覆盖「source 里译名较短/较机械」的常用发色、眼色、发型；不要让 alias 与 zh 完全重复。
const IMPORT_OVERRIDES = {
  // 发色：zh 改为更完整的「X色头发」，短写放进 aliases
  blonde_hair: { zh: '金色头发', aliases: ['金发', '金毛', '黄色头发'] },
  brown_hair: { zh: '棕色头发', aliases: ['棕发', '褐发', '棕毛'] },
  black_hair: { zh: '黑色头发', aliases: ['黑发', '黑毛'] },
  pink_hair: { zh: '粉色头发', aliases: ['粉发', '粉毛'] },
  white_hair: { zh: '白色头发', aliases: ['白发', '白毛'] },
  green_hair: { zh: '绿色头发', aliases: ['绿发', '绿毛'] },
  blue_hair: { zh: '蓝色头发', aliases: ['蓝发', '蓝毛'] },
  purple_hair: { zh: '紫色头发', aliases: ['紫发', '紫毛', '紫头发'] },
  red_hair: { zh: '红色头发', aliases: ['红发', '红毛'] },
  orange_hair: { zh: '橙色头发', aliases: ['橙发', '橘发', '橙毛'] },
  aqua_hair: { zh: '水蓝色头发', aliases: ['水蓝发', '水色头发', '青色头发'] },
  grey_hair: { zh: '灰色头发', aliases: ['灰发', '灰毛'] },
  silver_hair: { zh: '银色头发', aliases: ['银发', '银毛'] },
  two_tone_hair: { zh: '双色头发', aliases: ['双色发', '两色头发', '拼色头发'] },
  'two-tone_hair': { zh: '双色头发', aliases: ['双色发', '两色头发'] },
  multicolored_hair: { zh: '多色头发', aliases: ['多彩发', '彩色头发', '多色发'] },
  gradient_hair: { zh: '渐变发色', aliases: ['渐层发', '渐变头发', '渐变色头发'] },
  split_color_hair: { zh: '分色头发', aliases: ['分色发', '拼色发', '分染发色'] },
  light_blue_hair: { zh: '浅蓝色头发', aliases: ['浅蓝发', '淡蓝发', '浅蓝头发'] },

  // 常见眼色：source 的 zh「X瞳」保留，补「X色眼睛 / X眼 / X眸」
  red_eyes: { aliases: ['红色眼睛', '红眼', '红眸'] },
  blue_eyes: { aliases: ['蓝色眼睛', '蓝眼', '蓝眸'] },
  grey_eyes: { aliases: ['灰色眼睛', '灰眼', '灰眸'] },
  purple_eyes: { aliases: ['紫色眼睛', '紫眼', '紫眸'] },
  yellow_eyes: { aliases: ['黄色眼睛', '黄眼', '黄眸'] },
  green_eyes: { aliases: ['绿色眼睛', '绿眼', '绿眸'] },
  brown_eyes: { aliases: ['棕色眼睛', '棕眼', '棕眸'] },
  orange_eyes: { aliases: ['橙色眼睛', '橙眼', '橙眸'] },
  aqua_eyes: { aliases: ['水蓝色眼睛', '水蓝眼', '水蓝眸', '青色眼睛'] },
  pink_eyes: { aliases: ['粉色眼睛', '粉眼', '粉眸'] },
  black_eyes: { aliases: ['黑色眼睛', '黑眼', '黑眸'] },
  heterochromia: { aliases: ['异色眼', '双色瞳', '鸳鸯眼'] },

  // 常见发型（只补不重复的同义说法）
  long_hair: { aliases: ['长头发', '长发造型'] },
  very_long_hair: { aliases: ['很长的头发', '超长头发'] },
  short_hair: { aliases: ['短头发', '短发造型'] },
  medium_hair: { aliases: ['中长发', '中等长度头发'] },
  ponytail: { aliases: ['马尾辫', '马尾发'] },
  twintails: { aliases: ['双马尾辫', '双马尾发'] },
  braid: { aliases: ['麻花辫', '发辫'] },
  twin_braids: { aliases: ['双麻花辫', '双辫子'] },
  side_braid: { aliases: ['侧麻花辫', '侧边辫'] },
  french_braid: { aliases: ['法国辫', '法式麻花辫'] },
  bangs: { aliases: ['刘海儿', '额前刘海'] },
  hair_bun: { aliases: ['发髻', '丸子发髻'] },
  double_bun: { aliases: ['双发髻', '双侧丸子头'] },
  hime_cut: { aliases: ['公主头', '姬发式'] },
  ahoge: { aliases: ['翘发', '一撮呆毛'] },
  curly_hair: { aliases: ['卷曲发', '卷卷发'] },
  wavy_hair: { aliases: ['波浪发', '波浪卷发'] },
  straight_hair: { aliases: ['顺直发', '直长发'] },
  drill_hair: { aliases: ['钻头卷', '螺旋卷发'] },
};

// ── 手工补充：常见、语义经校准的构图 / 光影 / 场景 / 动作词条 ──────────────
// 依据 Anima calibration/reference 的 scene/danbooru_composition.yaml、
// danbooru_lighting_tags.yaml、danbooru_backgrounds.yaml 与 action/danbooru_pose_tags.yaml /
// danbooru_holding_tags.yaml 里的已验证标签；description 按原释义人工压缩为中文说明。
function manual(category, tag, zh, aliases, description) {
  return {
    tag, zh, aliases, category, description,
    example: '1girl, solo, ' + tag,
  };
}

const MANUAL_TERMS = [
  // ── 构图（danbooru_composition.yaml，59 个已校准标签中选常用项）──
  manual('composition', 'portrait', '胸像', ['肖像', '胸像构图', '肩部以上'],
    '从脸部到肩膀的人物景别，突出面部表情；比 close-up 稍远，注意不是半身像。'),
  manual('composition', 'upper_body', '上半身', ['半身', '半身像', '腰部以上'],
    '从脸部到腰部范围的取景，脸和手势通常都在画面内。'),
  manual('composition', 'cowboy_shot', '牛仔镜头', ['七分身', '中近景', '大腿中段以上'],
    '从脸部到大腿中段的取景，电影镜头常用，可同时看到手势与胯部。'),
  manual('composition', 'full_body', '全身', ['全身像', '全身照', '全身立绘'],
    '角色从头到脚完整出现在画面中。'),
  manual('composition', 'wide_shot', '远景', ['远景镜头', '大景别'],
    '角色完整且周围有大量环境空间，人物约占画面三分之一。'),
  manual('composition', 'close-up', '特写', ['近景', '特写镜头', '局部特写'],
    '镜头非常靠近主体，聚焦面部或某个局部细节。'),
  manual('composition', 'from_above', '俯视', ['俯拍', '俯视角', '自上而下'],
    '摄影机从角色上方向下拍摄，人物显得较小。'),
  manual('composition', 'from_below', '仰视', ['仰拍', '仰视角', '自下而上'],
    '摄影机从角色下方向上拍摄，人物显得高大、有压迫感。'),
  manual('composition', 'from_behind', '背面视角', ['背影', '背后视角', '背面'],
    '摄影机位于角色正后方，能看到背影。'),
  manual('composition', 'from_side', '侧面视角', ['侧面', '侧视', '侧拍'],
    '摄影机位于角色侧方，能看到侧脸或身体轮廓。'),
  manual('composition', 'straight-on', '正面视角', ['正面', '正对镜头', '正面直视'],
    '摄影机正对角色正面拍摄，画面端正。'),
  manual('composition', 'three-quarter_view', '四分之三视角', ['四分之三视角', '半侧面', '3/4视角'],
    '脸或身体微微侧转约四十五度的常见角度，兼顾立体感与正脸。'),
  manual('composition', 'dutch_angle', '倾斜镜头', ['斜角镜头', '荷兰角', '倾斜构图'],
    '画面整体倾斜、偏离水平线的构图，常用来表达不安或动感。'),
  manual('composition', 'profile', '侧脸', ['侧颜', '侧脸轮廓', '面部侧面'],
    '头部或面部呈侧面的角度，强调鼻梁和下巴的轮廓。'),
  manual('composition', 'depth_of_field', '景深', ['浅景深', '背景虚化'],
    '主体清晰而前景或背景虚化的摄影效果。'),
  manual('composition', 'bokeh', '散景', ['焦外光斑', '光斑背景', '光斑'],
    '焦点以外形成柔和圆形光斑的背景效果，夜景或灯光场景常见。'),
  manual('composition', 'foreshortening', '透视缩短', ['近大远小', '透视感'],
    '靠近镜头的部分被夸大的近大远小透视，手或脚伸向镜头时最明显。'),
  manual('composition', 'symmetry', '对称构图', ['左右对称', '对称'],
    '画面左右镜像平衡的构图，有庄重、均衡的感觉。'),
  manual('composition', 'negative_space', '留白', ['负空间', '大面积留白'],
    '主体周围留出大面积空背景，有极简、孤独或高级感。'),
  manual('composition', 'pov', '主观视角', ['第一人称视角', '第一人称'],
    '以画面中角色或观众的视线为第一人称视点。'),
  manual('composition', 'vignetting', '暗角', ['四角压暗', '暗角效果'],
    '画面四角逐渐变暗，把视线引向中心。'),
  manual('composition', 'motion_blur', '动态模糊', ['运动模糊', '拖影'],
    '运动物体出现拖影，用来表现速度感。'),
  manual('composition', 'silhouette', '剪影', ['逆光剪影', '黑色轮廓'],
    '主体呈全黑轮廓而背景明亮的图像。'),
  manual('composition', 'film_grain', '胶片颗粒', ['颗粒感', '噪点'],
    '模拟胶片摄影的细密颗粒质感，带复古或文艺气息。'),
  manual('composition', 'lens_flare', '镜头光晕', ['眩光', '光晕'],
    '强光在镜头内反射形成光斑或光环。'),

  // ── 光影（danbooru_lighting_tags.yaml）──
  manual('lighting', 'backlighting', '逆光', ['背光', '逆光拍摄', '背后打光'],
    '光源在角色背后，勾勒出发丝或身体边缘的亮线。'),
  manual('lighting', 'sidelighting', '侧光', ['侧向光', '侧打光', '单侧光'],
    '光源在角色一侧，使半边脸亮、半边脸暗，明暗对比明显。'),
  manual('lighting', 'underlighting', '底光', ['下方打光', '自下而上', '底光照明'],
    '光源从下方照上来，常在脸上形成反常的阴影。'),
  manual('lighting', 'overlighting', '顶光', ['顶部打光', '头顶光', '自上而下'],
    '光源在角色正上方，眼窝和下巴下方会形成阴影。'),
  manual('lighting', 'candlelight', '烛光', ['烛火', '蜡烛光', '烛光照明'],
    '蜡烛作为主要光源的暖黄色柔和光线。'),
  manual('lighting', 'sunlight', '日光', ['阳光', '太阳光', '日光照'],
    '太阳直射的光线，通常明亮、阴影边缘清晰。'),
  manual('lighting', 'moonlight', '月光', ['月色', '月光下', '月夜清光'],
    '夜间偏蓝白的冷色光线，柔和清冷。'),
  manual('lighting', 'neon_lights', '霓虹灯', ['霓虹光', '霓虹灯牌', '赛博霓虹'],
    '夜晚都市常见的彩色管状人造光源。'),
  manual('lighting', 'spotlight', '聚光灯', ['追光', '聚光灯光束'],
    '从上方照下的锥形光束集中在目标上，舞台感强。'),
  manual('lighting', 'light_rays', '光束', ['光柱', '丁达尔光', '耶稣光'],
    '可见的光柱从云层、窗户或缝隙中射出（又称 god rays）。'),
  manual('lighting', 'dappled_sunlight', '斑驳日光', ['树影阳光', '光斑日光', '斑驳阳光'],
    '阳光穿过树叶缝隙洒下的碎片状光斑。'),
  manual('lighting', 'window_shadow', '窗影', ['窗户投影', '窗框阴影'],
    '窗框形状投射在墙上或地面上的阴影。'),
  manual('lighting', 'golden_hour', '黄金时刻', ['黄金时段', '金色时刻'],
    '日出后或日落前的一段时间，阳光偏红、偏柔，影子较长。'),
  manual('lighting', 'twilight', '暮光', ['暮色', '黄昏余光'],
    '日落后天还没全黑的时段，天空常呈蓝紫色。'),
  manual('lighting', 'sunrise', '日出', ['朝阳', '日出时分'],
    '太阳升起的时刻，常带金色晨光。'),
  manual('lighting', 'sunset', '日落', ['夕阳', '落日'],
    '太阳落下的时刻，天空和光线偏橙、粉、金色。'),
  manual('lighting', 'night', '夜晚', ['夜间', '夜景', '晚上'],
    '夜间的场景或光照，以月光、灯光等较暗的光源为主。'),
  manual('lighting', 'evening', '傍晚', ['黄昏', '傍晚时分'],
    '太阳落山前后的傍晚时段，光线偏暖并逐渐变暗。'),
  manual('lighting', 'morning', '早晨', ['清晨', '早上'],
    '清晨时段，光线柔和、角度低，常带金或粉色。'),
  manual('lighting', 'day', '白天', ['白昼', '日间'],
    '白天的自然光环境。'),
  manual('lighting', 'dim_lighting', '昏暗照明', ['昏暗光线', '暗光', '低照度'],
    '整体光线较暗的环境，但并非全黑。'),
  manual('lighting', 'bloom', '泛光', ['光晕溢出', '柔光溢出', '泛光效果'],
    '高光部分向外柔和溢出的光晕，有梦幻唯美的效果。'),
  manual('lighting', 'chromatic_aberration', '色差', ['彩色边缘', '色散重影', 'RGB色差'],
    '由于色散产生的彩色边缘，可用于模拟镜头或故障艺术效果。'),
  manual('lighting', 'caustics', '焦散', ['水波光斑', '折射光斑'],
    '光线穿过水或玻璃后在表面形成的波状亮斑。'),
  manual('lighting', 'bioluminescence', '生物光', ['生物发光', '冷光点点', '荧光'],
    '萤火虫、水母等生物发出的冷色光。'),

  // ── 场景（danbooru_backgrounds.yaml + 常用、真实存在的 Danbooru 场景标签）──
  manual('scene', 'outdoors', '户外', ['室外', '户外场景', '外景'],
    '在室外或露天环境的场景。'),
  manual('scene', 'indoors', '室内', ['室内场景', '屋里', '内景'],
    '在室内的场景。'),
  manual('scene', 'simple_background', '简单背景', ['纯色背景', '极简背景', '简洁背景'],
    '没有可辨认环境元素的纯色或极简背景，角色是视觉焦点。'),
  manual('scene', 'white_background', '白色背景', ['白底', '纯白背景'],
    '以白色为主的背景，适合角色立绘展示。'),
  manual('scene', 'black_background', '黑色背景', ['黑底', '纯黑背景'],
    '以黑色为主的背景，主体突出、氛围偏暗。'),
  manual('scene', 'gradient_background', '渐变背景', ['渐变底', '色彩渐变'],
    '两种或多种颜色平滑过渡的背景。'),
  manual('scene', 'blurry_background', '模糊背景', ['背景虚化', '虚化背景'],
    '背景被虚化处理，角色清晰而环境柔和。'),
  manual('scene', 'abstract_background', '抽象背景', ['抽象底', '几何色块背景'],
    '由非具象的图形或色块构成的背景。'),
  manual('scene', 'forest', '森林', ['树林', '林间', '密林'],
    '被树木和植被覆盖的森林环境。'),
  manual('scene', 'ruins', '废墟', ['遗迹', '残垣断壁'],
    '破败、崩塌的废弃建筑或遗迹。'),
  manual('scene', 'cityscape', '城市景观', ['都市风景', '城市风景', '城市全景'],
    '城市或城区的建筑景观。'),
  manual('scene', 'church', '教堂', ['礼拜堂', '教堂内部'],
    '基督教礼拜场所，可指外观或内部。'),
  manual('scene', 'castle', '城堡', ['古堡', '城楼'],
    '大型中世纪防御建筑，有厚墙和塔楼。'),
  manual('scene', 'beach', '海滩', ['沙滩', '海边'],
    '有沙地与海面的海滩场景。'),
  manual('scene', 'library', '图书馆', ['藏书室', '阅览室'],
    '书架环绕的室内阅读空间。'),
  manual('scene', 'bedroom', '卧室', ['寝室', '睡房'],
    '有床且能看出房间特征的卧室。'),
  manual('scene', 'alley', '小巷', ['巷子', '胡同', '窄巷'],
    '城市建筑之间狭窄的小巷。'),
  manual('scene', 'sky', '天空', ['蓝天', '天幕'],
    '以天空为主景或大面积背景的画面。'),
  manual('scene', 'rain', '下雨', ['雨天', '雨景', '雨水'],
    '雨水从云中落下的场景。'),
  manual('scene', 'storm', '暴风雨', ['风暴', '雷雨'],
    '阴云密布并伴随强风大雨的恶劣天气。'),
  manual('scene', 'dungeon', '地牢', ['地窖', '地下牢房'],
    '地牢或地窖一类昏暗的地下场所。'),
  manual('scene', 'kitchen', '厨房', ['灶间', '烹饪间'],
    '住宅或餐厅中用于烹饪的房间。'),
  manual('scene', 'on_bed', '在床上', ['床上', '卧床'],
    '角色坐在或躺在床上。'),
  manual('scene', 'classroom', '教室', ['课室', '教室场景'],
    '有课桌和黑板的学校教室。'),
  manual('scene', 'cherry_blossoms', '樱花', ['樱花树', '樱吹雪', '落樱'],
    '盛开的樱花或飘落的樱花花瓣。'),
  manual('scene', 'starry_sky', '星空', ['繁星', '满天星', '星星夜空'],
    '布满星星的夜空。'),
  manual('scene', 'night_sky', '夜空', ['夜间天空', '夜晚天空'],
    '夜晚的天空。'),
  manual('scene', 'flower_field', '花田', ['花海', '花丛', '鲜花田野'],
    '大片花朵盛开的田野。'),
  manual('scene', 'rooftop', '屋顶', ['天台', '楼顶'],
    '建筑物的屋顶或天台。'),
  manual('scene', 'shrine', '神社', ['鸟居', '日本神社'],
    '日本神社建筑，常可见鸟居。'),
  manual('scene', 'snow', '雪', ['雪景', '下雪', '积雪'],
    '地面积雪或正在飘雪的场景。'),
  manual('scene', 'ocean', '海洋', ['大海', '海面'],
    '开阔的大海或海面场景。'),
  manual('scene', 'mountain', '山', ['山岭', '群山', '山脉'],
    '山峰或山脉景色。'),
  manual('scene', 'street', '街道', ['街道场景', '马路', '街景'],
    '城市或小镇的街道。'),

  // ── 动作（danbooru_pose_tags.yaml / danbooru_holding_tags.yaml）──
  manual('action', 'standing', '站立', ['站着', '站姿'],
    '双脚着地、身体直立的姿势。'),
  manual('action', 'sitting', '坐着', ['坐姿', '坐下'],
    '臀部着地或坐在椅子上的姿势。'),
  manual('action', 'walking', '行走', ['走路', '步行'],
    '角色正在向前走，常用前后迈步表现。'),
  manual('action', 'running', '奔跑', ['跑步', '跑动'],
    '四肢摆动、身体前倾的快速移动姿势。'),
  manual('action', 'jumping', '跳跃', ['跳起', '腾空跃起'],
    '双脚离地、身体向上的动作。'),
  manual('action', 'lying', '躺着', ['躺卧', '平躺'],
    '身体水平躺下（仰卧、俯卧或侧卧）。'),
  manual('action', 'on_back', '仰卧', ['仰躺', '仰面躺着'],
    '背部着地或床、面朝上的躺姿。'),
  manual('action', 'sleeping', '睡觉', ['睡着', '熟睡'],
    '闭眼休息、睡着了的姿态。'),
  manual('action', 'reading', '阅读', ['看书', '读书'],
    '低头看书或纸张，通常坐着。'),
  manual('action', 'kneeling', '跪着', ['跪姿', '双膝跪地'],
    '膝盖着地支撑身体的姿势。'),
  manual('action', 'squatting', '蹲着', ['蹲下', '蹲姿'],
    '膝盖弯曲、臀部压低但不着地的姿势。'),
  manual('action', 'stretching', '伸展', ['伸懒腰', '拉伸'],
    '伸展手臂或身体，常在运动前后。'),
  manual('action', 'leaning_forward', '前倾', ['身体前倾', '向前探身'],
    '上半身向前倾斜。'),
  manual('action', 'head_tilt', '歪头', ['偏头', '歪脑袋'],
    '头部向一侧倾斜，常显得好奇或可爱。'),
  manual('action', 'crossed_arms', '双臂交叉', ['抱臂', '交叉手臂'],
    '双臂交叉抱在胸前，可以显得自信或防备。'),
  manual('action', 'arms_up', '双臂上举', ['举起双手', '双手高举'],
    '双手高举过顶或抬到眼线以上。'),
  manual('action', 'peace_sign', '剪刀手', ['V字手势', '比耶'],
    '伸出食指和中指成 V 字的和平手势。'),
  manual('action', 'waving', '挥手', ['招手', '挥手打招呼'],
    '张开手掌左右摆动，表示打招呼或告别。'),
  manual('action', 'salute', '敬礼', ['行军礼', '敬军礼'],
    '手掌伸直、指尖靠近额头或太阳穴的敬礼动作。'),
  manual('action', 'heart_hands', '比心', ['双手比心', '爱心手势'],
    '双手指尖相对或交叠比出心形。'),
  manual('action', 'hug', '拥抱', ['抱着', '相拥'],
    '两人面对面用手臂环抱彼此。'),
  manual('action', 'princess_carry', '公主抱', ['横抱', '公主抱姿势'],
    '一人横抱另一人，一手托背、一手托腿弯。'),
  manual('action', 'fighting_stance', '战斗姿态', ['备战姿势', '格斗架势'],
    '双腿分开、重心下沉、抬手准备攻防的站姿。'),
  manual('action', 'holding_book', '拿书', ['捧书', '手持书本'],
    '手里拿着书本。'),
  manual('action', 'holding_umbrella', '撑伞', ['打伞', '举伞'],
    '手里撑着一把伞。'),
  manual('action', 'holding_flower', '拿花', ['手持花朵', '捧着花'],
    '手里拿着一朵花（花束用 holding_bouquet）。'),
  manual('action', 'holding_cat', '抱猫', ['抱着猫', '抱猫咪'],
    '怀里抱着一只猫。'),
  manual('action', 'holding_cup', '拿杯子', ['端杯子', '手持杯子'],
    '手里拿着杯子（茶杯、马克杯等）。'),
  manual('action', 'holding_phone', '拿手机', ['看手机', '手持手机'],
    '手里拿着手机。'),
  manual('action', 'holding_sword', '持剑', ['拿剑', '握剑'],
    '手里拿着一把剑。'),
  manual('action', 'eating', '吃东西', ['进食', '用餐'],
    '正在吃东西的动作。'),
  manual('action', 'dancing', '跳舞', ['舞蹈', '翩翩起舞'],
    '正在跳舞或舞蹈中的姿态。'),
];

// ── 时间：本地时区 ISO 字符串（与 Java 的 OffsetDateTime 输出风格一致）────────────
function nowIso() {
  const d = new Date();
  const pad = n => String(Math.abs(n)).padStart(2, '0');
  const offset = -d.getTimezoneOffset();
  const sign = offset >= 0 ? '+' : '-';
  return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) +
    'T' + pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds()) +
    sign + pad(Math.trunc(offset / 60)) + ':' + pad(offset % 60);
}

function blankTerm(tag, category) {
  return {
    tag, zh: '', aliases: [], category, description: '', example: '',
    source: 'builtin', favorite: false, createdAt: '', updatedAt: '',
  };
}

function main() {
  const translations = JSON.parse(fs.readFileSync(TRANSLATIONS_FILE, 'utf8'));
  const stamp = nowIso();
  const stats = {
    candidates: 0, imported: 0, manual: 0,
    ageDropped: 0, invalidTag: 0, unsafe: 0, bodySkipped: 0, duplicates: 0,
    unsafeExamples: [], invalidExamples: [],
  };
  const terms = [];
  const seen = new Set();
  const categoryIds = new Set(CATEGORIES.map(c => c.id));

  for (const [srcCat, table] of Object.entries(translations)) {
    if (srcCat === '_meta' || !table || typeof table !== 'object') continue;
    if (srcCat === 'age') {
      stats.ageDropped += Object.keys(table).length;
      continue;
    }
    const targetCategory = SOURCE_CATEGORY_MAP[srcCat];
    if (!targetCategory || !categoryIds.has(targetCategory)) continue; // 未映射的类别不冒险导入
    for (const [rawTag, rawZh] of Object.entries(table)) {
      stats.candidates++;
      const tag = normalizeTag(rawTag);
      if (!isValidTag(tag)) {
        stats.invalidTag++;
        if (stats.invalidExamples.length < 6) stats.invalidExamples.push(srcCat + ':' + rawTag);
        continue;
      }
      if (seen.has(tag)) { stats.duplicates++; continue; }
      if (srcCat === 'body' && BODY_SKIP.has(rawTag)) { stats.bodySkipped++; continue; }

      let zh = cleanZh(rawZh);
      let aliases = [];
      const override = IMPORT_OVERRIDES[tag];
      if (override) {
        if (override.zh) zh = override.zh;
        if (override.aliases) aliases = override.aliases.slice();
      }
      const term = blankTerm(tag, targetCategory);
      term.zh = zh;
      term.aliases = [...new Set(aliases.filter(a => a && a !== zh))];
      const hits = termSafetyHits(term);
      if (hits.length) {
        stats.unsafe++;
        if (stats.unsafeExamples.length < 12) {
          stats.unsafeExamples.push(srcCat + ':' + rawTag + ' [' + hits.join(',') + ']');
        }
        continue;
      }
      terms.push(term);
      seen.add(tag);
      stats.imported++;
    }
  }

  for (const raw of MANUAL_TERMS) {
    const tag = normalizeTag(raw.tag);
    const term = blankTerm(tag, raw.category);
    term.zh = cleanZh(raw.zh);
    term.aliases = [...new Set((raw.aliases || []).map(cleanZh).filter(a => a && a !== term.zh))];
    term.description = cleanZh(raw.description);
    term.example = cleanZh(raw.example);
    if (!isValidTag(tag) || !categoryIds.has(term.category)) {
      throw new Error('手动词条不合法：' + raw.tag + ' / ' + raw.category);
    }
    if (seen.has(tag)) { stats.duplicates++; continue; }
    const hits = termSafetyHits(term);
    if (hits.length) throw new Error('手动词条未通过词表检查（不应发生，请修改脚本）：' + tag + ' [' + hits.join(',') + ']');
    terms.push(term);
    seen.add(tag);
    stats.manual++;
  }

  // 统一补时间戳 / 来源，并按「分类顺序 + tag」排序，保证每次生成顺序稳定
  const catOrder = new Map(CATEGORIES.map(c => [c.id, c.order]));
  for (const term of terms) {
    term.source = 'builtin';
    term.favorite = false;
    term.createdAt = stamp;
    term.updatedAt = stamp;
  }
  terms.sort((a, b) => (catOrder.get(a.category) - catOrder.get(b.category)) ||
    (a.tag < b.tag ? -1 : a.tag > b.tag ? 1 : 0));

  const doc = {
    schema: SCHEMA,
    meta: { version: 1, updatedAt: stamp, count: terms.length },
    categories: CATEGORIES,
    terms: terms.map(t => ({
      tag: t.tag, zh: t.zh, aliases: t.aliases, category: t.category,
      description: t.description, example: t.example, source: t.source,
      favorite: t.favorite, createdAt: t.createdAt, updatedAt: t.updatedAt,
    })),
  };

  // 写入前再检查一遍词表与计数（防止手工数据或拼接逻辑漏网）
  for (const term of doc.terms) {
    const hits = termSafetyHits(term);
    if (hits.length) throw new Error('种子生成自检失败，词条未通过词表检查：' + term.tag + ' [' + hits.join(',') + ']');
  }
  if (doc.terms.length !== doc.meta.count) throw new Error('种子计数不一致');

  fs.mkdirSync(OUT_DIR, { recursive: true });
  const seedFile = path.join(OUT_DIR, 'seed.json');
  const libraryFile = path.join(OUT_DIR, 'library.json');
  const text = JSON.stringify(doc, null, 2) + '\n';
  writeUtf8(seedFile, text);

  let libraryAction;
  if (!fs.existsSync(libraryFile) || REPLACE_LIBRARY) {
    writeUtf8(libraryFile, text);
    libraryAction = REPLACE_LIBRARY && fs.existsSync(libraryFile) ? '已用新种子覆盖' : '已从种子新建';
  } else {
    libraryAction = '已存在，保持不动（要重置请加 --replace-library）';
  }

  const byCat = {};
  for (const c of CATEGORIES) byCat[c.id] = 0;
  for (const t of doc.terms) byCat[t.category]++;

  console.log('[OK] AnimaLite 本地提示词库种子已生成');
  console.log('  译名表     : ' + TRANSLATIONS_FILE);
  console.log('  seed.json  : ' + seedFile);
  console.log('  library.json: ' + libraryFile + '（' + libraryAction + '）');
  console.log('  种子词条   : ' + doc.terms.length + ' 条（译名导入 ' + stats.imported + ' + 手动补充 ' + stats.manual + '）');
  console.log('  分类分布   : ' + CATEGORIES.map(c => c.name + ' ' + byCat[c.id]).join(' / '));
  console.log('  过滤统计   : 候选 ' + stats.candidates + '；age 整类丢弃 ' + stats.ageDropped +
    '；非法 tag ' + stats.invalidTag + '；词表未通过 ' + stats.unsafe + '；body 保守排除 ' + stats.bodySkipped +
    '；去重 ' + stats.duplicates);
  if (stats.unsafeExamples.length) console.log('  未通过示例: ' + stats.unsafeExamples.join(' | '));
  if (stats.invalidExamples.length) console.log('  非法 tag 示例: ' + stats.invalidExamples.join(' | '));

  // 生成后自检：重新读盘 + 结构校验
  const reparsed = JSON.parse(fs.readFileSync(seedFile, 'utf8'));
  if (reparsed.schema !== SCHEMA || reparsed.terms.length !== reparsed.meta.count) {
    throw new Error('写盘后的 seed.json 自检失败');
  }
  console.log('[OK] 写盘自检通过：JSON 合法，schema=' + SCHEMA + '，count=' + reparsed.meta.count);
}

function writeUtf8(file, text) {
  const tmp = file + '.tmp';
  fs.writeFileSync(tmp, text, 'utf8');
  try {
    fs.renameSync(tmp, file);
  } catch (e) {
    try { fs.unlinkSync(tmp); } catch (_) { /* ignore */ }
    throw e;
  }
}

main();
