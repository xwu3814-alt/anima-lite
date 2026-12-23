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
 * LocalModelCatalog / ModelRefreshService 的纯本地单元测试。
 *
 * 只在系统临时目录里造一个假的 ComfyUI/models 目录：
 * 不联网、不访问真实 ComfyUI、不依赖本机模型；每种情况都覆盖新增/删除/修改与无变化不通知，
 * 结束后递归删除临时目录。
 *
 * 可单独跑：{@code java -Dfile.encoding=UTF-8 -cp <classes> animlite.service.LocalModelCatalogSelfTest}
 * 也可由 TestAll 调用 {@link #runTests()}。
 */
public final class LocalModelCatalogSelfTest {

    private static final String TAG = "LocalModelCatalog";
    private static int passed;
    private static int failed;

    private LocalModelCatalogSelfTest() {
    }

    /** 方便独立运行的入口；由 TestAll 调用时使用 runTests()。 */
    public static void main(String[] args) {
        int failures = runTests();
        if (failures > 0) {
            System.exit(1);
        }
    }

    /** 打印 [PASS]/[FAIL]，返回失败数。 */
    public static int runTests() {
        passed = 0;
        failed = 0;
        System.out.println("  [LocalModelCatalog] 开始（临时目录造假的 models，不联网、不读真实模型）");
        Path temp = null;
        try {
            temp = Files.createTempDirectory("animlite-model-catalog-test-");
            runAll(temp);
        } catch (Throwable t) {
            failed++;
            System.out.println("  [FAIL] " + TAG + ": 自测异常 " + t);
            t.printStackTrace(System.out);
        } finally {
            deleteRecursively(temp);
        }
        System.out.println("  [LocalModelCatalog] " + passed + " passed, " + failed + " failed");
        return failed;
    }

    // ---------------------------------------------------------------- 主流程

    private static void runAll(Path temp) throws Exception {
        Path root = temp.resolve("ComfyUI");
        Path models = root.resolve("models");
        Path diffusionDir = models.resolve("diffusion_models");
        Path vaeDir = models.resolve("vae");
        Path lorasDir = models.resolve("loras");
        Path textEncodersDir = models.resolve("text_encoders");
        Path clipDir = models.resolve("clip");
        Path upscaleDir = models.resolve("upscale_models");

        // 有效模型：覆盖 5 个类别、两个 UNET 根、CLIP 两个根、中文目录、多层嵌套、大小写扩展名。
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

        LocalModelCatalog catalog = new LocalModelCatalog(root);

        // ---- 初始扫描：数量 / 类别 / 相对名 / 递归 / 过滤 / 元数据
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

        ModelEntry lora = find(catalog, ModelKind.LORA, "角色/风格/中文 LoRA.PT");
        check("中文嵌套：displayName 用正斜杠展示", lora != null && "角色/风格/中文 LoRA.PT".equals(lora.getDisplayName()), String.valueOf(lora));
        if (lora != null) {
            check("name 与 displayName 只差分隔符（name 保留原生分隔符）",
                lora.getDisplayName().equals(slashes(lora.getName())), lora.getName());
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

        ModelEntry modernUnet = find(catalog, ModelKind.UNET, "anima_base.safetensors");
        ModelEntry legacyUnet = find(catalog, ModelKind.UNET, "legacy.ckpt");
        check("UNET 名字不带根目录前缀：diffusion_models 与 unet 两个根都是 kind 相对名",
            modernUnet != null && legacyUnet != null
                && "diffusion_models/anima_base.safetensors".equals(slashes(modernUnet.getRelativePath()))
                && "unet/legacy.ckpt".equals(slashes(legacyUnet.getRelativePath()))
                && "anima_base.safetensors".equals(modernUnet.getDisplayName())
                && "legacy.ckpt".equals(legacyUnet.getDisplayName()),
            modernUnet + " | " + legacyUnet);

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

        // ---- contains：kind 相对名 / models 相对路径，两种分隔符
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

        // ---- comfyRoot 不存在 / models 不存在 / null：空列表、不崩、有状态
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

        // ---- 刷新服务：无变化不通知；新增/删除/改大小/改 mtime 的差异
        System.out.println("  [LocalModelCatalog] refreshNow 差异检测（监听器计数断言）");
        String fingerprintInitial = catalog.getFingerprint();
        ModelRefreshService service = new ModelRefreshService(catalog, 30_000L);
        try {
            AtomicInteger notifications = new AtomicInteger();
            service.addListener(summary -> notifications.incrementAndGet());

            ChangeSummary none = service.refreshNow();
            check("无变化：refreshNow 返回空差异（hasChanges=false）",
                !none.hasChanges() && none.getTotalCount() == 0 && !none.isFailed(), none.toString());
            check("无变化：监听器不通知（计数=0）", notifications.get() == 0, "notifications=" + notifications.get());
            check("无变化：指纹不变，扫描时间已更新",
                fingerprintInitial.equals(catalog.getFingerprint()) && catalog.lastScanTime() >= none.getScanTime(),
                "lastScan=" + catalog.lastScanTime() + " summaryScanTime=" + none.getScanTime());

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
            service.close();
        }

        // ---- 构造参数：默认 20s；可注入短间隔；间隔必须 >0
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
            new ModelRefreshService(catalog, 0L);
        } catch (IllegalArgumentException e) {
            invalidInterval = true;
        }
        check("构造：间隔 <=0 抛 IllegalArgumentException", invalidInterval, "");

        // ---- 定时线程：daemon、自动发现新增、无变化不通知、close 后停止
        System.out.println("  [LocalModelCatalog] 定时刷新（注入 40ms 间隔）");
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
            boolean notifiedBeforeChange = latch.await(450L, TimeUnit.MILLISECONDS);
            check("定时扫描首轮无变化：不通知",
                !notifiedBeforeChange && timerNotifications.get() == 0,
                "notifications=" + timerNotifications.get());

            write(upscaleDir.resolve("定时新增.safetensors"), "timer-new");
            boolean notified = latch.await(4L, TimeUnit.SECONDS);
            check("定时线程自动发现新增并通知（40ms 间隔）",
                notified && timerNotifications.get() == 1, "notifications=" + timerNotifications.get());
            check("定时新增已进入当前快照", catalog.contains(ModelKind.UPSCALE, "定时新增.safetensors"), "");

            timer.close();
            check("close() 后 isRunning()=false", !timer.isRunning(), "");
            write(vaeDir.resolve("close-after.safetensors"), "after-close");
            Thread.sleep(250L);
            check("close() 关掉线程池：之后的变化不再自动通知",
                timerNotifications.get() == 1, "notifications=" + timerNotifications.get());
            boolean rejected = false;
            try {
                timer.start();
            } catch (IllegalStateException e) {
                rejected = true;
            }
            check("close() 后 start() 抛 IllegalStateException", rejected, "");
        } finally {
            timer.close();
        }

        // ---- 整个 models 目录被删：按 removed 通知、列表清空、状态记录
        int countBeforeDelete = catalog.count();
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
        ChangeSummary goneAgain = catalog.refresh();
        check("目录不存在时重复 refresh：无变化、无异常", !goneAgain.hasChanges() && !goneAgain.isFailed(),
            goneAgain.toString());
    }

    // ---------------------------------------------------------------- 工具

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + TAG + ": " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + TAG + ": " + name + " | " + detail);
        }
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static String slashes(String path) {
        return path == null ? null : path.replace('\\', '/');
    }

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

    private static boolean hasName(LocalModelCatalog catalog, String displayName) {
        for (ModelEntry entry : catalog.all()) {
            if (entry.getDisplayName().equals(displayName)) {
                return true;
            }
        }
        return false;
    }

    private static ModelEntry find(LocalModelCatalog catalog, ModelKind kind, String displayName) {
        for (ModelEntry entry : catalog.get(kind)) {
            if (entry.getDisplayName().equals(displayName)) {
                return entry;
            }
        }
        return null;
    }

    private static <T> T first(List<T> list) {
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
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
