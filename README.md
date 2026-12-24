# Anima Lite

> 角色库驱动的出图任务管理器（Java SE 课程作品）
>
> **2026-12 改版**：角色数据改为 **Anima 角色库快照**（只读，214 张 base 卡 + 3 张旧自定义卡）；
> 增加 **采集新角色**（Java 本地轻量采集：Danbooru + 可选 LLM）、**refcard（角色参考卡）**、**使用引导** 与 **创作词**。
> **2026-12-24 已落地**：LLM 提示词润色、本地提示词库（904 条，其中 551 条带中文/英文 description）、
> 本地模型扫描（20 秒刷新）、节点工作流（节点图 → 编译 → ComfyUI，已用新链路真实出图）、
> 图生图（底图 → latent → 手选 denoise 重绘）与角色标准预览。
> **2026-12-25**：新增角色改为 Java 内置的轻量链路（自动采集 + 手动新增，保存前统一检查标签）；
> Anima 后端采集保留为可选进阶入口。
> 组员先读：[docs/角色库模块-功能说明与实现思路.md](docs/角色库模块-功能说明与实现思路.md)
> （按“功能是什么 / 数据从哪来 / 实现思路 / 怎么验收”写，带分工与答辩提纲）。
> 整体设计（节点化 Anima 工作流 / 本地模型扫描 / 提示词库 / 润色）：
> [docs/整体设计-节点化工作流.md](docs/整体设计-节点化工作流.md)。
> 冲刺实施看板与统一问题清单：[实施计划-冲刺版.md](docs/实施计划-冲刺版.md) ·
> [实施问题清单.md](docs/实施问题清单.md)。

### 预览截图（docs/screenshots/）

| 主界面 | LLM 润色 |
|:--:|:--:|
| ![主界面](docs/screenshots/gui-main.png) | ![润色](docs/screenshots/prompt-polish.png) |
| **本地提示词库（904 条）** | **本地模型扫描（356 个）** |
| ![词库](docs/screenshots/prompt-library.png) | ![模型](docs/screenshots/model-catalog.png) |
| **放大 2x + 对比合成（ComfyUI CR Simple Image Compare）** | **图片预览（双击任务行）** |
| ![对比](docs/screenshots/compare-before-after.png) | ![预览](docs/screenshots/image-preview.png) |

真实出图（2026-12-24，`--online --selftest --ckpt=anima_baseV10`，节点编译链，832×1216）：
[docs/screenshots/real-generation.png](docs/screenshots/real-generation.png)。
放大 2x + 对比合成实测（2026-12-24，1724×1356，41.1 秒）：
[docs/screenshots/compare-before-after.png](docs/screenshots/compare-before-after.png)。
角色标准预览大图：[docs/screenshots/character-preview.png](docs/screenshots/character-preview.png)。
图生图真实重绘（denoise 0.5）：[docs/screenshots/img2img-result.png](docs/screenshots/img2img-result.png)。
本地轻量采集对话框：[docs/screenshots/local-collect.png](docs/screenshots/local-collect.png)。
手动新增角色对话框：[docs/screenshots/manual-add.png](docs/screenshots/manual-add.png)。

---

## 一、环境要求

| 项 | 要求 |
|:--|:--|
| JDK | 17 及以上（开发验证用 23.0.2） |
| 第三方依赖 | **无**（HTTP 用 JDK 自带 HttpClient，JSON 自己解析） |
| 联网 | 离线模式不需要；加 --online 才连本机 ComfyUI |
| Node.js | **仅导出 Anima 角色库快照 / 可选的 Anima 后端采集后刷新快照时用**（`tools/sync_anima_library.js`，Node 18+）；默认本地采集和纯出图都不需要 |
| Anima 后端 | 仅可选的「从 Anima 后端采集」需要（默认 `http://127.0.0.1:8000`）；默认本地采集不需要 |

---

## 二、目录结构

```
AnimaLite/
├─ build.bat / run.bat / selftest.bat     一键编译、运行、端到端自检
├─ test.bat                               编译 + 全模块自测（离线；LLM 用本地 mock；报告写 out/test-report.txt）
├─ sync_library.bat                       从 Anima 角色库导出快照（Node）
├─ install_extensions.bat                 检查/安装 ComfyUI 扩展（KJNodes 等；默认只检查）
├─ docs/
│  ├─ 角色库模块-功能说明与实现思路.md     组员版设计说明（数据 / 采集 / refcard）
│  ├─ 整体设计-节点化工作流.md             整体设计 v2（节点 / 模型扫描 / 词库 / 润色）
│  ├─ 提示词库-本地存储与中文使用设计.md    本地词库的 CRUD 与中文体验细化
│  ├─ 提示词库实现说明.md / 模型扫描说明.md / 工作流内核说明.md   落地后的接口、口径与实测
│  ├─ 依赖与插件清单.md                    ComfyUI 扩展、模型来源、验证命令
│  ├─ 实施计划-冲刺版.md / 实施问题清单.md 冲刺看板与统一问题上报
├─ tools/sync_anima_library.js            角色库快照导出脚本（只读 Anima character-db）
├─ tools/sync_character_previews.py       角色 standard 预览 → 360px JPEG 缩略图（需 Python+Pillow+PyYAML）
├─ tools/sync_prompt_library.js           提示词库种子导出（Anima translations → 常用子集）
├─ tools/extensions.json + setup_extensions.js  ComfyUI 扩展清单与检查/安装脚本
├─ data/settings.example.json              comfyRoot / comfyUrl / animaUrl / llm 示例
├─ data/
│  ├─ library/characters.json             Anima 角色库快照（214 张 base 卡，只读）
│  ├─ previews/*.jpg                      角色 standard 预览缩略图（208 张，246×360，4.4MB）
│  ├─ prompt_library/{seed,library}.json  本地提示词库（904 条，中文优先；.bak 运行时生成）
│  ├─ workflow_defs/anima_default.json    节点工作流定义（animlite.workflow.v1）
│  ├─ workflows/anima_basic.json          旧 API 模板，仅作编译等价性对照
│  ├─ cards/*.json                        旧自定义卡（3 张 OC）+ Java 本地采集角色（local_*.json）
│  └─ history.jsonl                       运行后自动生成的出图历史
├─ out/                                   出图产物（离线模式是占位图）
└─ src/animlite/
   ├─ Main.java                           入口：装配依赖 / 菜单 / 自检
   ├─ TestAll.java                        全模块自测入口
   ├─ model/       Artifact(抽象)；CharacterCard, RefCard, CharacterDraft, CollectTask, GenParams
   │               LoraSpec, PromptTerm, PromptCategory, ModelEntry, ModelKind
   ├─ backend/     ImageBackend(接口) ← ComfyUIBackend, MockBackend；AnimaClient
   ├─ service/     CharacterRepository, PromptComposer, TaskQueue, HistoryStore,
   │               CollectService, LibrarySync, LocalCharacterCollector, LocalCharacterStore,
   │               LocalModelCatalog, ModelRefreshService,
   │               LlmConfig, PromptPolishService, PromptLibraryService, AppSettings
   ├─ workflow/    WorkflowGraph / Node / Edge / NodeType, WorkflowValidator, WorkflowCompiler
   ├─ ui/          ConsoleMenu；gui/ MainFrame + LocalCollect / Collect / PromptPolish / PromptLibrary /
   │               ModelCatalog / ImagePreview 对话框 + GuideDialog + Frameshot
   ├─ util/        Json(极简解析/序列化), Log, Placeholder(内置占位图)
   └─ exception/   CardParseException, BackendException
```

---

## 三、怎么跑

```bat
build.bat            :: 编译，class 输出到 build 目录
run.bat              :: 默认：能连上 ComfyUI 就真出图，连不上自动回退离线占位
run.bat --online     :: 强制联网，连不上直接报错（确认环境时用）
run.bat --offline    :: 强制离线，永远不出网（机房演示最稳）
gui.bat              :: 图形界面（Swing，双击即可，不弹控制台窗口）
online.bat           :: 联网 + 控制台菜单
selftest.bat         :: 无交互自检：加载 -> 编排 -> 排队 -> 等完成 -> 读历史
test.bat             :: 编译 + 全模块自测（离线；LLM 用本地 mock；出现 [FAIL] 会以非 0 退出）
sync_library.bat     :: 从 Anima character-db 重新导出角色库快照（需要 Node + Anima 大项目）
run.bat --help       :: 打印全部命令行参数
run.bat --polish="紫色长发，暖光，看向观众"   :: 命令行真调一次 LLM 润色（需配置，见下）
```

**第一次用（GUI）：**

1. 双击 `gui.bat`；菜单「帮助 → 使用引导…」有同样内容的图文提示。
2. 左侧搜角色（例如 `菲伦` / `fern`）→ 右侧看 refcard → 调参数 → 在「创作词」写创作草稿（场景 / 光照 / 动作 / 表情 / 构图；可用「润色…」让 LLM 扩写）→ 点「提交任务」。
3. 要自己加角色：**数据 → 采集新角色（自动整理并入库）…**（自动查 Danbooru → 整理草稿 → 保存），
   或 **数据 → 手动新增角色…**（不联网，直接填字段）。两条路都会写入本地角色库、做同一套标签检查；
   **不需要 Anima 后端**。

组员本机怎么配 key、怎么用本地采集加角色、离线怎么写自定义卡：见
[组员配置与新增角色教程.md](docs/组员配置与新增角色教程.md)。

**快照怎么来：**

```bat
sync_library.bat
:: 等价于：node tools\sync_anima_library.js --anima="D:\AI\Anima" --out="data\library"
:: 只读 Anima character-db；只导 base 形态、appearance+clothing 标签
```

**角色标准预览** 单独由 `tools/sync_character_previews.py` 从 `preview.yaml` 的 `standard` 段导出：
208 张、最长边 360 的 JPEG（约 4.4MB），命名 `work__slug__base.jpg`，对应 `CharacterCard.id` 里的 `/` → `__`。
只导出 `standard` 段里可用的预览；没有可用标准预览的 6 个角色（Fern、Helena、Camellya、Changli、Jianxin、Ishtar）在界面显示「暂无预览」。
Java 侧按当前选中角色**按需加载**，不启动时一次读入全部；点击缩略图看大图。重新导出（可选，需 Python + Pillow + PyYAML）：

```bat
python tools\sync_character_previews.py
```

换 Anima 路径：`set ANIMA_ROOT=E:\某处\Anima` 再跑；或 `run.bat --anima-root=...` 配合
`--sync-library`。Anima 目录默认 `D:\AI\Anima`。

命令行新参数：`--anima=http://127.0.0.1:8000`（可选 Anima 采集后端）、`--anima-root=D:\AI\Anima`、
`--sync-library`（导出后退出）、`--polish=<草稿>`（LLM 润色冒烟）。完整列表：`run.bat --help`。

### 新增角色（Java 本地：自动采集 / 手动新增）

主入口：菜单 **数据 → 采集新角色（自动整理并入库）…**，或下方「采集新角色…」按钮。
整条链路都在 Java 里完成，**不依赖 Anima 大项目、Python 后端或 Node**：

1. 填角色名（英文更容易命中）和作品（可空），点 **自动采集**。
2. Java 调 Danbooru 的公开接口：`tags.json` 找 character 标签候选 → `posts.json` 统计帖子里的
   通用标签 → `wiki_pages.json` 取摘要；按帖子频率和规则归出外观 / 服装标签。
3. 如果 `data/settings.json` 的 `llm` 已配置（与润色共用，见下一节），再让模型在候选标签里
   整理中文名、外观、服装和说明；未配置或调用失败时退回规则归类，仍能采集。
4. 草稿会在对话框里**可编辑**：显示名、英文名、触发词、主体、外观 / 服装 / 负面标签都能改。
   点 **保存到本地角色库** 后写 `data/cards/local_<标签>.json`，角色库立刻重载并选中新角色。
5. 同一个 Danbooru 标签再次采集会提示覆盖。旧的自定义卡、`data/library/characters.json`
   快照都不受影响；无需重新导出 Anima 快照。

说明：自动采集需要联网；没网时可以手动填下面的字段保存，或用 `data/cards/*.json` 手工自定义卡。
Danbooru 的帖子标签只代表常见画法，不等于官方设定，保存前请核对；LLM 整理的标签被限制在
Danbooru 候选标签内，不会凭空生成新标签。组员配置、key 申请和离线方案见
[组员配置与新增角色教程.md](docs/组员配置与新增角色教程.md)。

**手动新增角色（不采集也能入库）**：菜单 **数据 → 手动新增角色…** 打开空白表单，填写显示名称、
英文名 / 触发词、主体标签、外观标签、服装标签、负面词后保存。不需要联网、不需要 key，
保存位置同样是 `data/cards/local_*.json`，来源显示「本地采集」。

手动新增和自动采集在保存前用**同一套标签检查**（`CharacterTagValidator` + `CharacterTagRules`）：

- 统一成小写、下划线写法并去重；
- 中文名或别名能对上本地提示词库时给出英文标签建议（例如「紫色头发」→ `purple_hair`）；
- 服装词放进外观（或外观词放进服装）会提示移到正确分类；
- 格式不合法、或不符合提示词入库标准的标签会拦住并列出原因，改完才能保存；
- 本地词库还没收录的标签会单独列出，保存前再确认一次（仍可写入角色提示词；
  想补解释可到本地提示词库新增/编辑）；
- 对话框里的 **检查标签** 按钮可以先只查看建议，不会改字段。

自动采集走 `LocalCharacterCollector`，手动新增走同一个对话框的空白表单；两者保存前都调用
`CharacterTagValidator.validate(...)`，所以手动填的词不会绕过自动采集的标准。

### 提示词润色（LLM）

主窗口「创作词」旁的 **润色…** 按钮（或菜单「提示词 → 润色创作词」）打开对话框：
输入中文/英文草稿 → 后台线程调用 OpenAI 兼容大模型 → 给出英文 Danbooru 风格标签建议 →
用户点 **采用建议并返回** 才写回“创作词”，**不会自动提交出图**。

- **只润色创作层**（动作/表情/构图/光照/场景）；角色身份块来自只读 refcard，不进模型、不会被改。
- 输入输出做统一词表检查；普通自然语言与常见描述可以通过。
- 配置：复制 `data/settings.example.json` 为 `data/settings.json`（已 gitignore），在 `llm` 里填
  `url` / `apiKey` / `model`（例如 `https://api.deepseek.com/chat/completions`、`deepseek-flash`）；
  或设置环境变量 `ANIMLITE_LLM_URL` / `ANIMLITE_LLM_API_KEY` / `ANIMLITE_LLM_MODEL`（优先级更高）。
  **key 不进 git**；仓库里只有占位符示例。未配置时不会崩，对话框会给出中文配置提示。
- 测试：`test.bat` 里的 `PromptPolishSelfTest` 用本机 `HttpServer` 模拟接口，离线跑成功/失败/坏响应等用例。
- 设计背景与取舍见 [整体设计-节点化工作流.md](docs/整体设计-节点化工作流.md) §5 与
  [实施问题清单.md](docs/实施问题清单.md) I-001/I-002。

**扩展 / 插件配置（组员装环境用）：**

```bat
install_extensions.bat                  :: 只读检查 ComfyUI 扩展（KJNodes 等）装没装
install_extensions.bat --list           :: 看扩展和模型的官方链接
install_extensions.bat --apply          :: 缺失的扩展 git clone 到 custom_nodes（需联网+git）
```

基本 Anima 出图必需的是 **ComfyUI-KJNodes**（`CFGZeroStar`）；ADetailer 需要 Impact Pack；
对比合成（`CR Simple Image Compare`）需要 **ComfyUI_Comfyroll_CustomNodes**。清单和官方链接见
[docs/依赖与插件清单.md](docs/依赖与插件清单.md)。脚本不下载模型、不写凭据；模型来源在清单里。

### 工作流：节点图 → 编译 → ComfyUI

2026-12-23 起只用 **Anima 工作流**，真实提交不再靠占位符模板：

```
data/workflow_defs/anima_default.json     （animlite.workflow.v1 节点图）
  → WorkflowGraph.load / copy
  → WorkflowCompiler.compile(graph, CompileContext)   // 校验 + 生成 API JSON
  → ComfyUI API JSON（UNETLoader / CLIPLoader / VAELoader / CFGZeroStar /
      CLIPTextEncode / EmptyLatentImage / KSampler / VAEDecode / SaveImage …）
  → POST /prompt → 轮询 /history → GET /view 下载
```

- 10 类节点类型：`prompt_positive`、`prompt_negative`、`lora_loader`、`txt2img`、`img2img`、
  `adetailer`、`upscale_model`、`preview_image`、`save_image`、`compare_image`
  （`compare_image` 编译成 Comfyroll 的 `CR Simple Image Compare`，并排合成 IMAGE 后接 save/preview；
  ComfyUI 核心的 `ImageCompare` 只是前端滑杆，不产出可保存合成图，所以没有用它当保存链路）。
- 默认图是**固定槽位的线性节点链 + 输出分支**，不是自由拖线画布：`txt2img`、正/负提示词、
  `preview_image`、`save_image` 启用；LoRA / 细节修复 / 放大 / 对比默认关闭。角色卡带 LoRA 时
  提交前会自动启用 `lora_loader`。对比需要前后差异：img2img 或同时启用 adetailer / upscale_model。
- **真实出图已验证（2026-12-24）**：`java -cp build animlite.Main --online --selftest --ckpt=anima_baseV10`
  用新编译链在 ComfyUI 成功出图（832×1216 / 20 步 / CFG 5.0，约 38 秒；输出
  `out/AnimaLite_00001_.png`）。
- GUI 菜单「工作流 → 节点与编译预览…」会显示当前启用的节点和编译后的 API JSON
  （只读预览、不提交）；实现与接口见 [docs/工作流内核说明.md](docs/工作流内核说明.md)。
- 旧的 `data/workflows/anima_basic.json` 只留给 `WorkflowSelfTest` 做编译等价性对照（不再用于提交）；
  单文件 SDXL 模板 `sdxl_checkpoint.json` 已删除（D1）。

### 本地模型扫描（LocalModelCatalog）

```bat
run.bat --models          :: 扫磁盘并列出模型，不请求 ComfyUI
```

- 扫描根：`data/settings.json → comfyRoot`（含 `main.py` 和 `models/` 的 ComfyUI 根）；
  也支持环境变量 `COMFYUI_ROOT` 或常见路径探测。目录不存在时列表为空、不崩溃。
- 类别目录（全部递归）：UNET = `diffusion_models/` + `unet/`；CLIP = `text_encoders/` + `clip/`
  （本机 CLIP 实际在 `text_encoders`）；VAE = `vae/`；LoRA = `loras/`；UPSCALE = `upscale_models/`。
- 名字：`getName()` 是能直接回传给 ComfyUI 的 **kind 根相对名**（Windows 上保留反斜杠），
  `getDisplayName()` 是正斜杠展示版，`getRelativePath()` 才相对 `models/`。GUI 显示用后者，提交用前者。
- `LocalModelCatalog` 构造即扫描；`ModelRefreshService` 每 20 秒比对一次指纹（路径 + 大小 + mtime），
  有变化才通知；GUI 菜单「模型 → 本地模型库…」可查看与立即刷新，「底模」下拉也来自本地 UNET 列表。
- **提交前校验**：UNET/CLIP/VAE/LoRA 必须在最新快照里；不在时先刷新一次，仍缺就中文报错、不提交。
- 本机 2026-12-24 实测：UNET 13 / CLIP 1 / VAE 5 / LORA 330 / UPSCALE 7 = **356 个**；详见
  [docs/模型扫描说明.md](docs/模型扫描说明.md)。

### 换底模 / 参数

```bat
run.bat --online --selftest --ckpt=anima_baseV10
run.bat --online --selftest --ckpt=anima_turboV11
run.bat --models                       :: 忘了名字就打这个
```

参数要跟着底模类型换（换错就是糊图，不是程序坏了）：

| 模型 | 步数 | CFG | 采样器 |
|:--|:--|:--|:--|
| anima_turboV11 / rdbt*Turbo / fnMoment*Turbo（蒸馏） | 8 | 1.0 | er_sde / simple |
| anima_baseV10 / Flanime / realDream / silvermoon（非蒸馏） | 20-30 | 4.0-5.0 | er_sde / simple |

图形界面里：「工作流」下拉显示当前节点工作流（第一版只有一个）；「底模」下拉是本地扫描出的 UNET。
`--wf=` 是旧参数，已废弃（现在固定使用 `data/workflow_defs/anima_default.json`）。

### 旧模板 anima_basic 只作对照

旧的数据流 `data/workflows/anima_basic.json` 仍然对应同一张出图链（UNETLoader → LoraLoader(可选) →
CFGZeroStar → KSampler(er_sde/simple)；CLIPLoader(qwen_3_06b) → 两个 CLIPTextEncode；
VAELoader(qwen_image_vae) → VAEDecode → SaveImage）。`WorkflowSelfTest` 会把节点图编译结果从
SaveImage 向上递归展开、与旧模板替换同一组参数后的结果规范化比较，确保没有退化。

真正提交走 compiler，不再做模板字符串替换。

### 挂 LoRA（角色卡里写，编译时自动串链）

角色卡可以声明自己要用哪些 LoRA：

```json
"loras": [
  { "name": "Anima\\工具\\细节\\AddMicroDetails_Anima_v1.safetensors", "strength": 0.8 }
]
```

提交时后端把 `LoraSpec` 列表交给 `CompileContext.setLoras(...)`，并启用节点图里的 `lora_loader`；
compiler 会在 UNET/CLIP 后串 `LoraLoader` 链（strength_model = strength_clip = strength），再把所有下游引用重接到最后一条。
LoRA 名字用本地扫描给出的 ComfyUI 相对名（本机 330 个可选），缺模型时提交前就会被中文拦下。

### 改工作流 / 扩节点

- 编辑 `data/workflow_defs/anima_default.json`（不要和旧 API 模板 `data/workflows/*.json` 混）。
- 节点 id 唯一；第一版每种节点最多启用一个，固定自动连线；`edges` 可以省略。
- 当前 `img2img` 已有底图/denoise 设置对话框并真实验证；`upscale_model` + `compare_image`
  （`CR Simple Image Compare`，需要 Comfyroll）也真实出图通过；`adetailer` 只有编译层 + 离线单测，
  默认 `detector` 为空、GUI 不能设置参数，尚无真实出图验证。GUI 的完整节点参数编辑器还没做。
- 字段与接口见 [docs/工作流内核说明.md](docs/工作流内核说明.md)。

### 图生图（底图 → latent → 手选 denoise）

- 右侧「出图模式」默认「文生图」；点 **图生图设置…**（或菜单「工作流 → 图生图（选择底图 / 降噪）…」）。
- 选一张底图（文件选择器默认打开 `out/`）并手选 denoise（0.05–1.00，步长 0.05）：
  - 确认后程序把底图复制到 `ComfyUI/input/animlite_<uuid>.<ext>`（`LoadImage` 只认 input 根目录里的文件名），
    启用 `img2img` 节点、关闭 `txt2img`；
  - 编译器接 `LoadImage → VAEEncode → KSampler(denoise) → VAEDecode`，steps/CFG/seed/LoRA/提示词与文生图共用；
  - denoise 越小越接近原图，1.00 等同文生图；随时可以重开对话框改。
- **恢复文生图**（对话框按钮或菜单）切回默认 txt2img；默认节点图里 img2img 节点存在但关闭。
- **真实出图已验证（2026-12-24）**：`out/AnimaLite_00004_.png`（832×1216，denoise 0.5，约 35 秒；
  底图是 `out/AnimaLite_00001_.png`）。

### 图片预览与对比

- **角色标准预览**：选中角色时，右侧 refcard 旁显示 `data/previews/` 里的 standard 缩略图（208 张，最长边 360）；
  按需加载当前角色，点击缩略图看大图；没有预览的角色显示「暂无预览」。缩略图由 `tools/sync_character_previews.py`
  从 Anima `preview.yaml` 的 **standard** 段导出。
- **任务产物预览**：双击下方任务行（或「任务 → 预览选中产物…」）打开 `ImagePreviewDialog`；只读取本项目 `out/` 下
  的任务产物，自适应窗口显示文件名、尺寸、大小。
- **对比合成**：菜单「工作流 → 模型放大 2x + 对比合成（演示）」在内存里启用 `upscale_model` 与 `compare_image`，
  提交后 ComfyUI 用 `CR Simple Image Compare` 生成 SOURCE/RESULT（或 BEFORE/AFTER）并排图，经 SaveImage 落盘，
  任务产物本身就是一张对比图，可在预览里看。关闭开关恢复默认 txt2img 链。
- 对比需要 Comfyroll 扩展；`install_extensions.bat --check` 会检查 `CR Simple Image Compare` 的安装情况（见清单）。
- 只有 `compare_image` 是跑不起来的：合成图还要接 preview 或 save；txt2img 没有前后差异时也会中文报错。

### 出图效果不对（糊、发灰、细节塌）

先看上面的参数表，八成是步数/CFG 和底模类型不匹配。另外：

1. 蒸馏模型用 20 步反而过曝，非蒸馏模型用 8 步必然糊；
2. 模型名过期会被本地扫描拦下：菜单「模型 → 本地模型库」刷新，或跑 `run.bat --models` 对照；
3. LoRA 强度过高容易变形；本项目按 Anima 约定默认 1.0，只有作者特别说明才调低；
4. 工作流编译失败时，GUI 会显示中文原因（缺模型 / 缺图片 / 参数越界），不会提交半成品。

### 连不上时的排错顺序

1. `curl http://127.0.0.1:8188/system_stats` 有没有返回 JSON —— 没有说明 ComfyUI 没起或端口不同；
2. 日志「连不上 ComfyUI」→ 端口/URL 不对，用 `--comfy=` 指定；
3. 日志「HTTP 400」→ 模型名过期或工作流参数不合法，刷新模型库后重试；
4. 日志「底模/CLIP/VAE 不在本地模型目录」→ 检查 `data/settings.json → comfyRoot`；
5. 一直“运行中” → 显存不够，降尺寸/步数，或换 turbo 底模。

两个额外开关（做报告/录视频时很有用）：

```bat
run.bat --gui                     :: 图形界面
run.bat --snapshot=out/gui.png    :: 离屏渲染一张界面截图（不弹窗，报告「运行截图」直接用它）
```

---

## 四、类结构（报告「二、系统设计」可直接用）

```mermaid
classDiagram
    class Artifact {
        <<abstract>>
        -String id
        -String name
        -List~String~ tags
        +toPromptBlock() String
        +render() String
    }
    class CharacterCard {
        -String series
        -String character
        -String morph
        -List~String~ negativeTags
        -GenParams defaults
    }
    class ImageBackend {
        <<interface>>
        +submit(GenerationRequest) String
        +poll(handle) TaskResult
        +isAvailable() boolean
    }
    class MockBackend
    class ComfyUIBackend
    class TaskQueue {
        +submit(PromptBundle, cardId, creative) String
        +snapshot() List
    }
    class HistoryStore
    class PromptComposer
    class ConsoleMenu

    Artifact <|-- CharacterCard
    ImageBackend <|.. MockBackend
    ImageBackend <|.. ComfyUIBackend
    PromptComposer ..> Artifact : 读取标签
    TaskQueue --> ImageBackend : 依赖接口
    TaskQueue --> HistoryStore : 写记录
    ConsoleMenu --> TaskQueue
    ConsoleMenu --> PromptComposer
```

> 2026-12 新增的核心类：`WorkflowGraph` / `WorkflowNode` / `NodeType` / `WorkflowValidator` /
> `WorkflowCompiler`（节点图 → API JSON）；`LocalModelCatalog` / `ModelRefreshService`（本地模型扫描）；
> `PromptLibraryService`（本地词库）；`PromptPolishService` + `LlmConfig`（LLM 润色）；
> `TestAll`（统一测试入口）。旧 `WorkflowLibrary` 只用来读旧模板作对照，不再参与提交。

---

## 五、课程知识点落点（报告「四」可直接对照）

| 知识点 | 代码位置 | 怎么讲 |
|:--|:--|:--|
| 抽象类 | model/Artifact.java | 角色卡共享 id、名称、标签；render() 是模板方法 |
| 继承 | CharacterCard extends Artifact，重写 toPromptBlock() | 父类统一身份数据与提示词形态 |
| 接口 | backend/ImageBackend | 上层只认接口，换后端不改业务代码 |
| 多态（运行期） | Main.createBackend() 返回 MockBackend 或 ComfyUIBackend | 一行参数切换，答辩现场可演示 |
| 集合框架 | CharacterRepository(LinkedHashMap)、TaskQueue(ConcurrentHashMap/Deque)、PromptComposer(LinkedHashSet 去重)、HistoryStore(Comparator 排序) | 四种容器各有明确理由 |
| 异常处理 | 自定义 CardParseException / BackendException；IOException、NumberFormatException、IllegalArgumentException | 坏卡片跳过、输入非法重来、网络失败重试 3 次 |
| IO 流 | util/Json + 仓库读文件、HistoryStore 追加写 JSONL | Files.readString / BufferedWriter 字符流 |
| 多线程 | TaskQueue: ExecutorService + 工作线程轮询 + volatile / 并发容器 | 主线程不阻塞，可边排队边看进度 |
| 网络 | ComfyUIBackend: HttpClient POST /prompt、GET /history、/view | 真实 HTTP 调用 + JSON 解析 |
| GUI | ui/gui/MainFrame（JFrame + JSplitPane + JTable/JComboBox/JSpinner） | 控制台与图形界面共用同一套 service，界面层可替换 |
| GUI 线程模型 | SwingUtilities.invokeLater 建界面；javax.swing.Timer 每 400ms 刷新任务表 | 界面只在 EDT 上动，耗时任务交给 TaskQueue 工作线程 |
| 表格数据模型 | CardTableModel / TaskTableModel 继承 AbstractTableModel | 视图与数据分离（Swing 版 MVC） |
| JSON 图改造 | ComfyUIBackend.injectLoras() | 把工作流当数据结构读进来、插节点、改连线再序列化回去 |

**2026-12 角色库模块新增的落点：**

| 知识点 | 代码位置 | 怎么讲 |
|:--|:--|:--|
| 数据快照 + 兼容加载 | CharacterRepository.reload / loadLibrary / fromJson | Anima 快照 + 旧 data/cards 并存；坏记录跳过；LinkedHashMap 保序 |
| 只读视图（refcard） | model/RefCard | 界面展示与提示词身份块共用一个只读视图，不复制存储 |
| 集合去重与顺序 | PromptComposer.compose(card, params, extraTags[, extraNegativeTags]) | LinkedHashSet 标签级去重；身份→创作顺序；场景/光照不设预设；警告列表 |
| 网络客户端 | backend/AnimaClient | HttpClient HTTP/1.1；超时、状态码、JSON 响应解析；finalize 固定 false |
| 定时轮询服务 | service/CollectService | ScheduledExecutorService daemon；3s 轮询；终态停止；回调切 EDT |
| 外部进程 IO | service/LibrarySync | ProcessBuilder 调 Node 导出脚本；读进程输出；失败信息提示 |
| 采集对话框 | ui/gui/CollectDialog | 输入/进度/verify 摘要/确认按钮；后台线程 + invokeLater |
| 本地轻量采集 | service/LocalCharacterCollector + LocalCharacterStore + ui/gui/LocalCollectDialog | HttpClient 调 Danbooru 的 tags/posts/wiki；JSON 解析与标签频率统计；规则归类 + 可选 LLM 整理；Swing 后台线程；原子写入 `data/cards/local_*.json` 后重载角色库 |
| 使用引导 | ui/gui/GuideDialog + ConsoleMenu.printGuide | 每一步说清楚做什么；三分钟上手 |

**2026-12-23/24 冲刺新增的落点：**

| 知识点 | 代码位置 | 怎么讲 |
|:--|:--|:--|
| 图片预览 | ui/gui/ImagePreviewDialog + MainFrame 缩略图 | `ImageIO.read` / `ImageIcon` 读图 + 自适应绘制（保持比例、双线性插值）；任务产物校验 `realPath` 在 `out/` 内；角色预览按 id 按需加载 `data/previews/` 的 standard 缩略图 |
| 对比合成节点 | workflow/WorkflowCompiler + NodeType | `compare_image` 编译为 `CR Simple Image Compare`；前一图来自 `load_image`（img2img）或 `vae_decode`（放大/细节修复前），后一图为最终结果；合成 IMAGE 再接 save/preview |
| LLM 配置与调用 | service/LlmConfig + PromptPolishService | OpenAI 兼容 `chat/completions`；key 只从 env / gitignored settings 读取；超时、HTTP 错误、坏 JSON 都变成中文提示返回；SwingWorker 在后台调用 |
| 建议结果模型 | service/PolishResult + ui/gui/PromptPolishDialog | OK / REJECTED / ERROR 三态；新增/移除标签 diff；用户点「采用」才写回，不自动提交 |
| 节点图与编译 | src/animlite/workflow/* | Graph / Node / Edge、NodeType 10 类、Validator、Compiler；端口类型 + 固定槽位自动连线；LoRA 自动串链并重接；img2img / upscale / FaceDetailer / compare（CR Simple Image Compare）编译已写 |
| 本地模型扫描 | LocalModelCatalog + ModelRefreshService | 五类目录递归扫描；指纹 = 路径 + 大小 + mtime；20s 定时；监听器切回 EDT；提交前双重校验；kind 根相对名 vs 展示名 |
| 本地提示词库 | PromptLibraryService + PromptLibraryDialog | JSON 单库 + `.bak` + `.tmp` + `ATOMIC_MOVE`，失败回滚内存；中文/别名/说明搜索；分类/收藏/CRUD；输入校验；损坏先 `.bak` 再 seed |
| 测试自动化 | TestAll + 各 *SelfTest + test.bat | 不依赖 JUnit；每个模块 `runTests()` 打印 PASS/FAIL 并返回失败数；统一入口、非 0 退出、报告写到 `out/test-report.txt` |

---

## 六、分工（2 人，对应报告「三、分工」）

按包切分，边界就是文件边界，谁改谁的包不交叉：

| 成员 | 负责文件 | 行数 | 要讲清的东西 |
|:--|:--|--:|:--|
| **组长** | `model/*`、`service/*`、`util/*`、`exception/*`、`ui/ConsoleMenu.java` | 1848（52%） | 抽象类与继承、提示词编排与去重、线程池 + 轮询 + 重试、JSONL 历史读写、菜单输入校验 |
| **江成杰** | `backend/*`、`ui/gui/*`、`Main.java` | 1735（48%） | 接口与多态、HttpClient 联网、离线 Mock 兜底、工作流占位符与 LoRA 注入、Swing 界面与 EDT 线程模型 |

> 答辩是「随机抽人主讲 + 代码走查」：两人都要能讲自己那 1700 行里的任意一段。代码走查时按包提问——问 `TaskQueue` 找组长，问 `ComfyUIBackend` 或 `MainFrame` 找江成杰。

> 上表是旧版行数；2026-12 新增的角色库模块（`RefCard` / `CollectService` / `AnimaClient` / `CollectDialog` /
> `CharacterRepository.reload` / `PromptComposer` 新版等）归属见
> [docs/角色库模块-功能说明与实现思路.md](docs/角色库模块-功能说明与实现思路.md) §5，实际行数以 `git diff --stat` 为准。

> 提交记录：两人各自用**自己的 git 身份**提交（`git config user.name/user.email`），报告里附 GitHub 提交列表与贡献者截图。

---

## 七、已知边界（报告「六、总结与反思」的诚实素材）

1. 提示词编排是「Anima 角色库快照的身份块（trigger + 分类标签） + 用户创作词」的规则拼接，不是 Anima 的完整 NL 身份句渲染器；这是课程规模的简化（身份块与 refcard 一致、去重已做）。**场景/光照/构图/动作不设预设**：它们属于创作层、互相牵制，写在「创作词」里并由 LLM 润色或手工输入，不做机械拼装（原 `data/scenes` 已删除）。
2. 没有数据库，历史是 JSONL 追加文件；数据量大时性能会退化，可换 SQLite。
3. `--online` 依赖本机 ComfyUI 与本地模型目录；不同机器的模型清单不同。模型名/节点不兼容由本地扫描 + 提交前校验 + 中文报错兜底。
4. 目前无鉴权、无并发上限配置，属于课程规模。
5. 没有引入 JUnit（课程机房零依赖），但已有 `test.bat` 的模块自测 + `--selftest` 端到端；测试类放在 `src` 里。
6. 界面没有做国际化（硬编码中文）、没有记住上次选择的参数，属于课程规模。
7. 「采集新角色」的本地轻量版需要联网访问 Danbooru；未配 LLM 时按帖子频率与词形规则归类，质量有限。
   它只覆盖 Danbooru 一个来源，不代表完整官方设定；原 Anima 后端采集保留为可选进阶，需要 Node.js +
   Anima 大项目 backend 在跑；离线时仍可浏览快照和手写自定义卡。
8. 角色库快照只导 base 形态，218 个 Anima 角色里 4 个未纳入导出，实际导出 214 张；另有 3 张旧 OC 自定义卡。
9. 节点化第一版是**固定槽位的线性链**（不是自由连线画布）；GUI 的节点清单/编译预览是只读的，完整节点参数编辑尚未做（`img2img` 有专用设置对话框，放大/对比有演示开关）。真实出图已验证：默认 txt2img、`upscale_model` + `compare_image`（放大 2x + 并排对比，1724×1356）、`img2img`（denoise 0.5，832×1216，35s）；`adetailer` 仍只有编译器与离线单测，默认 `detector` 为空、没有真实出图。对比合成用 Comfyroll `CR Simple Image Compare`（核心 `ImageCompare` 只是前端滑杆、不产可保存合成图），需要装 Comfyroll 扩展；默认 txt2img 没有前后差异时，单开 compare 会中文报错。角色标准预览是 `data/previews/` 的 208 张 standard 缩略图；任务产物预览只读 `out/` 下文件。
10. 提示词库：本地搜索/分类/收藏/新增/编辑/删除/恢复备份已完成；CSV/JSON 导入导出、Danbooru Wiki 在线查询未做（Wiki 是设计中的加分项）；种子 904 条来自 Anima 翻译表；目前 551 条带 `description`，其余留空可手动补。
11. 润色：LLM 主路径已真调验证（DeepSeek Flash）；未配置时是中文错误提示，没有离线规则兜底；模型给出的标签未做 Danbooru 存在性校验，采用前需人工核对。
12. 模型扫描不比对文件内容哈希：大小 + mtime 都没变的内容替换检测不到；普通改名/增删/改文件可发现。

---

## 八、与 Anima 的关系

Anima 是 Node.js + Python 的完整出图体系（角色库、校准库、多底模、自然语言翻译）。
本项目从它那里复用角色与提示词资产；采集主路径已改为 Java 内轻量实现，不再重写 Anima 的四源管线：

1. **角色库数据**：`tools/sync_anima_library.js` 读 Anima `character-db`（经 `char_loader`）导出快照
   `data/library/characters.json`：只含 base 形态、appearance/clothing 标签；
2. **采集流程的分工**：默认走 Java 内置的轻量采集（Danbooru tags/posts/wiki → 可选 LLM 整理 →
   `data/cards/local_*.json`）。如果本机有完整 Anima 大项目，仍可在菜单选「从 Anima 后端采集（可选）…」：
   Java 只做 HTTP 客户端——`POST /api/collect` → 轮询任务 → 看 verify → 用户点确认（`finalize:false`）
   → 导出快照刷新；四源采集 / LLM 提炼 / 事务化落库仍在 Anima 后端；
3. **refcard 思路**：Java 的 `RefCard` 是快照里一条 CharacterCard 的只读视图，界面展示与提示词身份块共用它。
4. **提示词库种子**：`tools/sync_prompt_library.js` 从 Anima `calibration/reference/translations.json` 导出
   常用子集（904 条，只读源文件，结果提交在 `data/prompt_library/`）。
5. **润色思路**：参考本机 ComfyUI-Prompt-Assistant 的「调 OpenAI 兼容模型 → 返回扩写结果」与 Anima 的配置，
   但系统提示词、输出 JSON 约定与其他预设都在 Java 项目内重写，没有直接搬运。
6. **角色标准预览**：`tools/sync_character_previews.py` 只读 `preview.yaml` 的 `standard` 段，导出 208 张
   360px 缩略图到 `data/previews/`，界面按选中角色按需加载。

Anima 侧本次还修了 5 个入库卡点（前置查重、warning 放行、单源空占位、补采不改状态、Civitai 同名词过滤），
并用菲伦跑通「采集 → 入库 → refcard → 出图测试」；详见
[docs/角色库模块-功能说明与实现思路.md](docs/角色库模块-功能说明与实现思路.md) §6。
