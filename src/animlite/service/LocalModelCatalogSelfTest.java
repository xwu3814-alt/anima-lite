package animlite.service;

import animlite.model.ModelEntry;
import animlite.model.ModelKind;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * ═══ 模块 10 · 本地模型扫描 · 自测 ═══
 *
 * 【一句话】LocalModelCatalog / ModelRefreshService 的纯本地单元测试：在系统临时目录造一个假的
 *           ComfyUI/models，覆盖扫描过滤、指纹差异、定时刷新与异常路径，结束后递归删除临时目录。
 * 【主流程位置】上游：模块 12 TestAll#main 通过 runTests() 汇总调用，也可用 main() 单独跑；
 *              下游：被测的本模块 LocalModelCatalog（扫描/快照/差异）与 ModelRefreshService（定时/通知）。
 * 【课程知识点】Files.createTempDirectory 临时目录夹具、CountDownLatch + AtomicInteger 跨线程断言、
 *              Files.setLastModifiedTime 制造 mtime 变化、Files.walk 逆序递归清理、try-finally 资源释放。
 * 【建议读法】runTests()（总框架）→ runAll() 按测试组读（夹具 → 初始扫描 → contains → 缺失目录
 *              → refreshNow 差异 → 构造参数 → 定时线程 → 目录被删）→ 末尾工具方法。
 *
 * 只在系统临时目录里造一个假的 ComfyUI/models 目录：
 * 不联网、不访问真实 ComfyUI、不依赖本机模型；每种情况都覆盖新增/删除/修改与无变化不通知，
 * 结束后递归删除临时目录。
 *
 * 可单独跑：{@code java -Dfile.encoding=UTF-8 -cp <classes> animlite.service.LocalModelCatalogSelfTest}
 * 也可由 TestAll 调用 {@link #runTests()}。
 */
public final class LocalModelCatalogSelfTest {

    private static final String TAG = "LocalModelCatalog"; // 日志前缀：TestAll 汇总输出里认出本模块
    private static int passed; // 本轮通过计数（runTests 开头清零）
    private static int failed; // 本轮失败计数（runTests 开头清零）

    private LocalModelCatalogSelfTest() {
        // 私有构造：纯静态工具类，不允许被 new（同模块 1 Main 的惯例）。
    }

    /**
     * 方便独立运行的入口；由 TestAll 调用时使用 runTests()。
     * 有失败就 exit(1)：脚本/批处理可用退出码判断结果。
     */
    public static void main(String[] args) {
        int failures = runTests();
        if (failures > 0) {
            System.exit(1);
        }
    }

    /**
     * 测试总框架：清零计数 → 建临时目录 → runAll() 跑全部测试组 → finally 递归删临时目录。
     * 调用方：模块 12 TestAll#main（汇总入口）与本类 main()（单独运行）。
     * 兜住 Throwable：夹具崩了也只记一次失败，不影响 TestAll 汇总其它模块。
     *
     * @return 失败数（0 = 全部通过）
     */
    public static int runTests() {
        passed = 0;
        failed = 0;
        System.out.println("  [LocalModelCatalog] 开始（临时目录造假的 models，不联网、不读真实模型）");
        Path temp = null;
        try {
            // ── 建隔离临时目录：每轮夹具都是全新的，不污染真实环境 ──
            temp = Files.createTempDirectory("animlite-model-catalog-test-");
            runAll(temp);
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] " + TAG + ": 自测异常 " + t);
            t.printStackTrace(System.out);
        } finally {
            deleteRecursively(temp); // 无论成败都清理临时目录
        }
        System.out.println("  [LocalModelCatalog] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    // ---------------------------------------------------------------- 主流程

    /**
     * 测试主体：先造夹具（有效模型 + 应被忽略的文件），再按 7 个断言测试组顺序执行
     * （初始扫描 → contains → 缺失目录 → refreshNow 差异 → 构造参数 → 定时线程 → 目录被删）。
     * 只被 runTests() 调用；异常向上抛由 runTests() 兜住计失败。
     */
    private static void runAll(Path temp) throws Exception {
        // ── 夹具第 1 步：在临时目录下造假的 ComfyUI 根目录与各类别子目录 ──
        Path root = temp.resolve("ComfyUI");
        Path models = root.resolve("models");
        Path diffusionDir = models.resolve("diffusion_models");
        Path vaeDir = models.resolve("vae");
        Path lorasDir = models.resolve("loras");
        Path textEncodersDir = models.resolve("text_encoders");
        Path clipDir = models.resolve("clip");
        Path upscaleDir = models.resolve("upscale_models");

        // ── 夹具第 2 步：写 11 个有效模型文件（CLIP 同名去重后应剩 10 个）──
        // 有效模型：覆盖 5 个类别、两个 UNET 根、CLIP 两个根、中文目录、多层嵌套、大小写扩展名。
        // 文件内容是随便的文本：扫描只看文件名/大小/mtime，不读模型内容。
        write(diffusionDir.resolve("anima_base.safetensors"), "anima-base-unet");
        write(models.resolve("unet").resolve("legacy.ckpt"), "legacy-unet");
        write(textEncodersDir.resolve("qwen_3_06b_base.safetensors"), "qwen-clip");
        write(clipDir.resolve("clip_only.safetensors"), "clip-only");
        write(textEncodersDir.resolve("shared.safetensors"), "clip-shared-from-text-encoders");
        write(clipDir.resolve("shared.safetensors"), "clip-shared-from-clip");
        write(vaeDir.resolve("qwen_image_vae.safetensors"), "qwen-vae");
        write(vaeDir.resolve("中文目录").resolve("vae中文.safetensors"), "chinese-vae");
        write(lorasDir.resolve("角色").resolve("风格").resolve("中文 LoRA.PT"), "chinese-lora");
        write(lorasDir.resolve("Anima").resolve("工具").resolve("加速").resolve("x.bin"), "nested-lora");
        write(upscaleDir.resolve("4x-UltraSharp.pth"), "upscale-model");

        // ── 夹具第 3 步：写一批「不该被收」的文件，验证过滤规则 ──
        // 应被忽略：扩展名不对、隐藏文件/目录、.part/.tmp 及其中间态、备份后缀。
        write(lorasDir.resolve("说明.txt"), "not a model");
        write(lorasDir.resolve("preview.png"), "not a model");
        write(lorasDir.resolve("model.json"), "{}");
        write(lorasDir.resolve(".hidden.safetensors"), "hidden");
        write(lorasDir.resolve(".hidden_dir").resolve("inside.safetensors"), "hidden-dir");
        write(lorasDir.resolve("x.safetensors.part"), "temp");
        write(lorasDir.resolve("y.tmp"), "temp");
        write(lorasDir.resolve("z.part.safetensors"), "temp-infix");
        write(lorasDir.resolve("w.tmp.safetensors"), "temp-infix");
        write(lorasDir.resolve("backup.safetensors~"), "backup");

        // 构造即扫描：new 完直接断言首次扫描结果
        LocalModelCatalog catalog = new LocalModelCatalog(root);

        // ── 测试组 1：初始扫描——数量 / 类别 / 相对名 / 递归 / 过滤 / 元数据 ──
        check("初始扫描：总数 10", catalog.count() == 10, "count=" + catalog.count() + " " + names(catalog));
        check("初始扫描：UNET=2（diffusion_models + unet 都扫）", catalog.get(ModelKind.UNET).size() == 2, catalog.get(ModelKind.UNET).toString());
        check("初始扫描：CLIP=3（text_encoders + clip 合并去重）", catalog.get(ModelKind.CLIP).size() == 3, catalog.get(ModelKind.CLIP).toString());
        check("初始扫描：VAE=2（含中文子目录）", catalog.get(ModelKind.VAE).size() == 2, catalog.get(ModelKind.VAE).toString());
        check("初始扫描：LORA=2（多层嵌套、.PT 大写也认）", catalog.get(ModelKind.LORA).size() == 2, catalog.get(ModelKind.LORA).toString());
        check("初始扫描：UPSCALE=1", catalog.get(ModelKind.UPSCALE).size() == 1, catalog.get(ModelKind.UPSCALE).toString());
        check("all() 数量与各类别合计一致，重复调用稳定", catalog.all().size() == 10 && catalog.all().equals(catalog.all()), "");
        check("isAvailable=true、lastScanTime>0、指纹非空",
            catalog.isAvailable() && catalog.lastScanTime() > 0 && !catalog.getFingerprint().isEmpty(),
            "available=" + catalog.isAvailable() + " lastScan=" + catalog.lastScanTime());
        check("getComfyRoot() 是规范化的绝对路径", root.toAbsolutePath().normalize().equals(catalog.getComfyRoot()),
            String.valueOf(catalog.getComfyRoot()));
        check("getStatus() 记录可用状态", catalog.getStatus().contains("模型目录可用"), catalog.getStatus());

        boolean immutable;
        try {
            // 故意调 add 触发 UnsupportedOperationException，证明 all() 是不可变列表
            catalog.all().add(null);
            immutable = false;
        } catch (UnsupportedOperationException e) {
            immutable = true;
        }
        check("all() 返回不可变列表", immutable, "");

        check("过滤：txt/png/json 不收",
            !hasName(catalog, "说明.txt") && !hasName(catalog, "preview.png") && !hasName(catalog, "model.json"), "");
            check("过滤：隐藏文件/隐藏目录/临时文件/备份不收",
            !hasName(catalog, ".hidden.safetensors") && !hasName(catalog, "inside.safetensors")
                && !hasName(catalog, "x.safetensors.part") && !hasName(catalog, "y.tmp")
                && !hasName(catalog, "z.part.safetensors") && !hasName(catalog, "w.tmp.safetensors")
                && !hasName(catalog, "backup.safetensors~"), "");

        // 挑一个中文多层嵌套 LoRA，逐项核对三种名字（name/displayName/relativePath）与磁盘元数据
        ModelEntry lora = find(catalog, ModelKind.LORA, "角色/风格/中文 LoRA.PT");
        check("中文嵌套：displayName 用正斜杠展示", lora != null && "角色/风格/中文 LoRA.PT".equals(lora.getDisplayName()), String.valueOf(lora));
        if (lora != null) {
            check("name 与 displayName 只差分隔符（name 保留原生分隔符）",
                lora.getDisplayName().equals(slashes(lora.getName())), lora.getName());
            // 这条只在 Windows（反斜杠分隔符）上有意义；其它平台短路为 true
            check("Windows 下 name 保留反斜杠", File.separatorChar != '\\' || lora.getName().contains("\\"), lora.getName());
            check("LoRA name = kind 相对名（不含 loras/ 前缀）", !lora.getDisplayName().startsWith("loras/"), lora.getDisplayName());
            check("relativePath 相对 models 目录（含 loras/ 前缀）",
                "loras/角色/风格/中文 LoRA.PT".equals(slashes(lora.getRelativePath())), lora.getRelativePath());
            check("file 是绝对路径且真实存在", lora.getFile().isAbsolute() && Files.isRegularFile(lora.getFile()), String.valueOf(lora.getFile()));
            check("size/mtime 与磁盘一致",
                lora.getSize() == Files.size(lora.getFile())
                    && lora.getMtime() == Files.getLastModifiedTime(lora.getFile()).toMillis(),
                "size=" + lora.getSize() + " mtime=" + lora.getMtime());
        }

        // 两个 UNET 根各出一个模型：验证名字不带根目录前缀（kind 相对名）
        ModelEntry modernUnet = find(catalog, ModelKind.UNET, "anima_base.safetensors");
        ModelEntry legacyUnet = find(catalog, ModelKind.UNET, "legacy.ckpt");
        check("UNET 名字不带根目录前缀：diffusion_models 与 unet 两个根都是 kind 相对名",
            modernUnet != null && legacyUnet != null
                && "diffusion_models/anima_base.safetensors".equals(slashes(modernUnet.getRelativePath()))
                && "unet/legacy.ckpt".equals(slashes(legacyUnet.getRelativePath()))
                && "anima_base.safetensors".equals(modernUnet.getDisplayName())
                && "legacy.ckpt".equals(legacyUnet.getDisplayName()),
            modernUnet + " | " + legacyUnet);

        // CLIP 两个根目录放了同名 shared.safetensors：验证去重只留一个，且优先根 text_encoders 胜出
        ModelEntry sharedClip = find(catalog, ModelKind.CLIP, "shared.safetensors");
        long sharedCount = 0;
        for (ModelEntry entry : catalog.get(ModelKind.CLIP)) {
            if ("shared.safetensors".equals(entry.getDisplayName())) {
                sharedCount++;
            }
        }
        check("CLIP 多根目录同名去重：只保留一个，优先 text_encoders",
            sharedCount == 1 && sharedClip != null
                && "text_encoders/shared.safetensors".equals(slashes(sharedClip.getRelativePath())),
            "sharedCount=" + sharedCount + " " + sharedClip);

        // ── 测试组 2：contains——kind 相对名 / models 相对路径 × 正/反斜杠四种写法都认；错 kind/不存在/null 均 false ──
        check("contains：LoRA kind 相对名（正斜杠）", catalog.contains(ModelKind.LORA, "角色/风格/中文 LoRA.PT"), "");
        check("contains：LoRA kind 相对名（反斜杠）", catalog.contains(ModelKind.LORA, "角色\\风格\\中文 LoRA.PT"), "");
        check("contains：LoRA models 相对路径（正斜杠）", catalog.contains(ModelKind.LORA, "loras/角色/风格/中文 LoRA.PT"), "");
        check("contains：LoRA models 相对路径（反斜杠）", catalog.contains(ModelKind.LORA, "loras\\角色\\风格\\中文 LoRA.PT"), "");
        check("contains：UNET kind 相对名与 models 相对路径（两种分隔符）",
            catalog.contains(ModelKind.UNET, "anima_base.safetensors")
                && catalog.contains(ModelKind.UNET, "diffusion_models/anima_base.safetensors")
                && catalog.contains(ModelKind.UNET, "diffusion_models\\anima_base.safetensors")
                && catalog.contains(ModelKind.UNET, "unet/legacy.ckpt"), "");
        check("contains：CLIP 两个根目录里的名字都认",
            catalog.contains(ModelKind.CLIP, "qwen_3_06b_base.safetensors")
                && catalog.contains(ModelKind.CLIP, "clip/clip_only.safetensors")
                && catalog.contains(ModelKind.CLIP, "text_encoders\\qwen_3_06b_base.safetensors"), "");
        check("contains：错 kind / 不存在 / 临时文件 / null 均为 false",
            !catalog.contains(ModelKind.CLIP, "anima_base.safetensors")
                && !catalog.contains(ModelKind.LORA, "不存在.safetensors")
                && !catalog.contains(ModelKind.LORA, "z.part.safetensors")
                && !catalog.contains(null, "x") && !catalog.contains(ModelKind.LORA, null), "");

        // ── 测试组 3：三种坏输入——根不存在 / 根存在但没有 models / null，都要空列表、不崩、状态写明原因 ──
        Path missingRoot = temp.resolve("不存在的ComfyUI");
        LocalModelCatalog missing = new LocalModelCatalog(missingRoot);
        check("comfyRoot 不存在：不崩、列表为空",
            missing.count() == 0 && missing.all().isEmpty() && missing.get(ModelKind.UNET).isEmpty()
                && missing.get(ModelKind.CLIP).isEmpty(), names(missing));
        check("comfyRoot 不存在：isAvailable=false 且状态写明原因",
            !missing.isAvailable() && missing.getStatus().contains("模型目录不存在"), missing.getStatus());
        check("comfyRoot 不存在：contains 为 false、lastScanTime 仍记录",
            !missing.contains(ModelKind.UNET, "anything.safetensors") && missing.lastScanTime() > 0,
            "lastScan=" + missing.lastScanTime());

        Path noModelsRoot = temp.resolve("只有根目录没有models");
        Files.createDirectories(noModelsRoot);
        LocalModelCatalog noModels = new LocalModelCatalog(noModelsRoot);
        check("根存在但 models 不存在：空列表、不崩、状态有记录",
            noModels.count() == 0 && !noModels.isAvailable() && noModels.getStatus().contains("模型目录不存在"),
            noModels.getStatus());

        LocalModelCatalog nullRoot = new LocalModelCatalog(null);
        check("comfyRoot=null：按未配置处理，不崩",
            nullRoot.count() == 0 && !nullRoot.isAvailable() && nullRoot.getComfyRoot() == null
                && nullRoot.getStatus().contains("未配置"), nullRoot.getStatus());

        // ── 测试组 4：refreshNow 差异检测——无变化不通知；新增/删除/改大小/改 mtime 各通知一次 ──
        System.out.println("  [LocalModelCatalog] refreshNow 差异检测（监听器计数断言）");
        String fingerprintInitial = catalog.getFingerprint();
        // 注入 30 秒长间隔且不 start()：本组只用手动 refreshNow()，避免定时线程干扰计数断言
        ModelRefreshService service = new ModelRefreshService(catalog, 30_000L);
        try {
            // 监听器只计数：通知次数是本组的核心断言（AtomicInteger 跨线程安全）
            AtomicInteger notifications = new AtomicInteger();
            service.addListener(summary -> notifications.incrementAndGet());

            // ── 无变化：指纹不动、不通知，但扫描时间要更新 ──
            ChangeSummary none = service.refreshNow();
            check("无变化：refreshNow 返回空差异（hasChanges=false）",
                !none.hasChanges() && none.getTotalCount() == 0 && !none.isFailed(), none.toString());
            check("无变化：监听器不通知（计数=0）", notifications.get() == 0, "notifications=" + notifications.get());
            check("无变化：指纹不变，扫描时间已更新",
                fingerprintInitial.equals(catalog.getFingerprint()) && catalog.lastScanTime() >= none.getScanTime(),
                "lastScan=" + catalog.lastScanTime() + " summaryScanTime=" + none.getScanTime());

            // ── 新增：写一个新 LoRA → refreshNow 应报 added=1 并通知一次 ──
            Path addedFile = models.resolve("loras").resolve("新角色").resolve("新增 LoRA.safetensors");
            write(addedFile, "new-lora");
            ChangeSummary added = service.refreshNow();
            check("新增文件 → added=1（removed/changed=0）",
                added.getAddedCount() == 1 && added.getRemovedCount() == 0 && added.getChangedCount() == 0
                    && added.hasChanges(), added.toString());
            ModelEntry addedEntry = first(added.getAdded());
            check("added 条目：kind / 名称 / 相对路径正确",
                addedEntry != null && addedEntry.getKind() == ModelKind.LORA
                    && "新角色/新增 LoRA.safetensors".equals(addedEntry.getDisplayName()),
                String.valueOf(addedEntry));
            check("新增：监听器计数 +1 (=1)", notifications.get() == 1, "notifications=" + notifications.get());
            check("新增后快照更新：count=11 且 contains 新模型",
                catalog.count() == 11 && catalog.contains(ModelKind.LORA, "新角色\\新增 LoRA.safetensors"), "");
            check("指纹随新增变化", !fingerprintInitial.equals(catalog.getFingerprint()), "");
            ChangeSummary repeat = service.refreshNow();
            check("新增后再扫无变化：不重复通知", !repeat.hasChanges() && notifications.get() == 1, "");

            // ── 删除：删掉一个 VAE → removed=1、contains 变 false ──
            Path deletedFile = vaeDir.resolve("qwen_image_vae.safetensors");
            Files.delete(deletedFile);
            ChangeSummary removed = service.refreshNow();
            check("删除文件 → removed=1（added/changed=0）",
                removed.getRemovedCount() == 1 && removed.getAddedCount() == 0
                    && removed.getChangedCount() == 0 && removed.hasChanges(), removed.toString());
            ModelEntry removedEntry = first(removed.getRemoved());
            check("removed 条目：VAE / qwen_image_vae.safetensors",
                removedEntry != null && removedEntry.getKind() == ModelKind.VAE
                    && "qwen_image_vae.safetensors".equals(removedEntry.getDisplayName()), String.valueOf(removedEntry));
            check("删除：监听器计数 +1 (=2)，contains 变 false，count=10",
                notifications.get() == 2 && !catalog.contains(ModelKind.VAE, "qwen_image_vae.safetensors")
                    && catalog.count() == 10, "notifications=" + notifications.get());

            // ── 改大小：给同一文件追加字节 → changed=1，modifications 能对照前后 ──
            Path sizeFile = diffusionDir.resolve("anima_base.safetensors");
            long sizeBefore = Files.size(sizeFile);
            byte[] more = "-appended-bytes".getBytes(StandardCharsets.UTF_8);
            Files.write(sizeFile, more, StandardOpenOption.APPEND);
            String fingerprintBeforeSize = catalog.getFingerprint();
            ChangeSummary resized = service.refreshNow();
            check("改大小 → changed=1（added/removed=0）",
                resized.getChangedCount() == 1 && resized.getAddedCount() == 0 && resized.getRemovedCount() == 0,
                resized.toString());
            ChangeSummary.Modification sizeMod = first(resized.getModifications());
            check("modifications 的 before/after：同一路径、size 变大",
                sizeMod != null && sizeMod.getBefore().getDisplayName().equals(sizeMod.getAfter().getDisplayName())
                    && sizeMod.getBefore().getSize() == sizeBefore
                    && sizeMod.getAfter().getSize() == sizeBefore + more.length,
                String.valueOf(sizeMod));
            check("changed 条目是新大小",
                first(resized.getChanged()) != null && first(resized.getChanged()).getSize() == sizeBefore + more.length,
                String.valueOf(first(resized.getChanged())));
            check("改大小：监听器计数 +1 (=3) 且指纹变化",
                notifications.get() == 3 && !fingerprintBeforeSize.equals(catalog.getFingerprint()), "");

            // ── 改 mtime：大小不变、只把修改时间拨后 5 秒 → 仍算 changed（指纹含 mtime）──
            Path mtimeFile = textEncodersDir.resolve("qwen_3_06b_base.safetensors");
            long oldMtime = Files.getLastModifiedTime(mtimeFile).toMillis();
            long unchangedSize = Files.size(mtimeFile);
            Files.setLastModifiedTime(mtimeFile, FileTime.fromMillis(oldMtime + 5000L));
            String fingerprintBeforeMtime = catalog.getFingerprint();
            ChangeSummary touched = service.refreshNow();
            check("只改 mtime → changed=1（加/删=0）",
                touched.getChangedCount() == 1 && touched.getAddedCount() == 0 && touched.getRemovedCount() == 0,
                touched.toString());
            ModelEntry touchedEntry = find(catalog, ModelKind.CLIP, "qwen_3_06b_base.safetensors");
            ChangeSummary.Modification mtimeMod = first(touched.getModifications());
            check("只改 mtime：size 不变、mtime 更新且 before/after 可追溯",
                touchedEntry != null && touchedEntry.getSize() == unchangedSize
                    && touchedEntry.getMtime() == oldMtime + 5000L
                    && mtimeMod != null
                    && mtimeMod.getBefore().getMtime() == oldMtime
                    && mtimeMod.getAfter().getMtime() == oldMtime + 5000L,
                String.valueOf(touchedEntry));
            check("改 mtime：监听器计数 +1 (=4) 且指纹变化",
                notifications.get() == 4 && !fingerprintBeforeMtime.equals(catalog.getFingerprint()), "");
        } finally {
            service.close(); // 无论断言成败都关服务（本组没 start()，close 只做状态清理）
        }

        // ── 测试组 5：构造参数——默认 20s；未 start 不运行；间隔 <=0 抛异常 ──
        ModelRefreshService defaults = new ModelRefreshService(catalog);
        try {
            check("默认间隔 20 秒（DEFAULT_INTERVAL_MILLIS=20000）",
                defaults.getIntervalMillis() == 20_000L
                    && defaults.getIntervalMillis() == ModelRefreshService.DEFAULT_INTERVAL_MILLIS, "");
            check("未 start() 时 isRunning()=false", !defaults.isRunning(), "");
        } finally {
            defaults.close();
        }
        boolean invalidInterval = false;
        try {
            // 故意传 0 触发 IllegalArgumentException，验证构造校验
            new ModelRefreshService(catalog, 0L);
        } catch (IllegalArgumentException e) {
            invalidInterval = true;
        }
        check("构造：间隔 <=0 抛 IllegalArgumentException", invalidInterval, "");

        // ── 测试组 6：定时线程——自动发现新增、无变化不通知、close 后停止且不能复活 ──
        System.out.println("  [LocalModelCatalog] 定时刷新（注入 40ms 间隔）");
        // 注入 40ms 短间隔加速测试；CountDownLatch 让主线程跨线程等「第一次通知」
        ModelRefreshService timer = new ModelRefreshService(catalog, 40L);
        try {
            AtomicInteger timerNotifications = new AtomicInteger();
            CountDownLatch latch = new CountDownLatch(1);
            timer.addListener(summary -> {
                timerNotifications.incrementAndGet();
                latch.countDown();
            });
            timer.start();
            check("start() 后 isRunning()=true", timer.isRunning(), "");
            // 450ms ≈ 十来轮扫描：期间没改文件，应当一次都不通知
            boolean notifiedBeforeChange = latch.await(450L, TimeUnit.MILLISECONDS);
            check("定时扫描首轮无变化：不通知",
                !notifiedBeforeChange && timerNotifications.get() == 0,
                "notifications=" + timerNotifications.get());

            // 写一个新文件，最多等 4 秒让定时线程自动发现并通知
            write(upscaleDir.resolve("定时新增.safetensors"), "timer-new");
            boolean notified = latch.await(4L, TimeUnit.SECONDS);
            check("定时线程自动发现新增并通知（40ms 间隔）",
                notified && timerNotifications.get() == 1, "notifications=" + timerNotifications.get());
            check("定时新增已进入当前快照", catalog.contains(ModelKind.UPSCALE, "定时新增.safetensors"), "");

            timer.close();
            check("close() 后 isRunning()=false", !timer.isRunning(), "");
            // close 后再写文件并等 250ms（好几个刷新周期）：确认不再自动通知
            write(vaeDir.resolve("close-after.safetensors"), "after-close");
            Thread.sleep(250L);
            check("close() 关掉线程池：之后的变化不再自动通知",
                timerNotifications.get() == 1, "notifications=" + timerNotifications.get());
            boolean rejected = false;
            try {
                // close() 之后再 start() 必须抛 IllegalStateException（不能复活）
                timer.start();
            } catch (IllegalStateException e) {
                rejected = true;
            }
            check("close() 后 start() 抛 IllegalStateException", rejected, "");
        } finally {
            timer.close();
        }

        // ── 测试组 7：整个 models 目录被删——按 removed 报告、列表清空、状态记录、重复刷新不崩 ──
        int countBeforeDelete = catalog.count();
        // 直接删掉整个 models 目录：refresh 应把原有模型全部报 removed，而不是抛异常
        deleteRecursively(models);
        ChangeSummary gone = catalog.refresh();
        check("models 目录被删：refresh 返回 removed=原数量，列表清空",
            countBeforeDelete > 0 && gone.getRemovedCount() == countBeforeDelete
                && gone.getAddedCount() == 0 && gone.getChangedCount() == 0 && catalog.count() == 0,
            "before=" + countBeforeDelete + " " + gone);
        check("models 目录被删：isAvailable=false，状态写明不存在，扫描时间更新",
            !catalog.isAvailable() && catalog.getStatus().contains("模型目录不存在") && catalog.lastScanTime() > 0,
            catalog.getStatus());
        check("models 目录被删：contains 全为 false",
            !catalog.contains(ModelKind.UNET, "anima_base.safetensors")
                && !catalog.contains(ModelKind.LORA, "角色/风格/中文 LoRA.PT"), "");
        // 再刷一次：空对空比较，无变化、无异常
        ChangeSummary goneAgain = catalog.refresh();
        check("目录不存在时重复 refresh：无变化、无异常", !goneAgain.hasChanges() && !goneAgain.isFailed(),
            goneAgain.toString());
    }

    // ---------------------------------------------------------------- 工具

    /** 断言计数器：通过打 [PASS]，失败打 [FAIL] 附详情；不抛异常，不中断后续测试组。 */
    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + TAG + ": " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + TAG + ": " + name + " | " + detail);
        }
    }

    /** 夹具写入：自动建父目录 + 写文本。内容随意——扫描只看文件名/大小/mtime，不读模型内容。 */
    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** 反斜杠转正斜杠：路径断言跨平台可比（null 安全）。 */
    private static String slashes(String path) {
        return path == null ? null : path.replace('\\', '/');
    }

    /** 把全部条目dump成「类别:展示名」列表，失败时当详情输出。 */
    private static String names(LocalModelCatalog catalog) {
        StringBuilder sb = new StringBuilder("[");
        for (ModelEntry entry : catalog.all()) {
            if (sb.length() > 1) {
                sb.append(", ");
            }
            sb.append(entry.getKind()).append(':').append(entry.getDisplayName());
        }
        return sb.append(']').toString();
    }

    /** 全列表里是否存在某 displayName（过滤断言用）。 */
    private static boolean hasName(LocalModelCatalog catalog, String displayName) {
        for (ModelEntry entry : catalog.all()) {
            if (entry.getDisplayName().equals(displayName)) {
                return true;
            }
        }
        return false;
    }

    /** 按类别 + displayName 找条目；找不到返回 null。 */
    private static ModelEntry find(LocalModelCatalog catalog, ModelKind kind, String displayName) {
        for (ModelEntry entry : catalog.get(kind)) {
            if (entry.getDisplayName().equals(displayName)) {
                return entry;
            }
        }
        return null;
    }

    /** null 安全取首元素：空列表/null 返回 null，避免断言代码 NPE。 */
    private static <T> T first(List<T> list) {
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    /**
     * 递归删除临时目录：Files.walk 逆序排序 = 先删子再删父（目录非空删不掉）。
     * 只被 runTests 的 finally 与测试组 7 调用；清理失败不影响测试结果统计。
     */
    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            // reverseOrder：深的排前面，保证删目录时里面已空
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响测试结果统计
                }
            });
        } catch (IOException ignored) {
            // 清理失败不影响测试结果统计
        }
    }
}
