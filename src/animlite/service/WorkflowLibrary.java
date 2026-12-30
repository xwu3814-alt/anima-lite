package animlite.service;

import animlite.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ═══ 模块 10 · 本地模型扫描 · 旧工作流模板库 ═══
 *
 * 【一句话】旧版「占位符模板」工作流仓库：读 data/workflows/*.json 里的 API 格式 JSON 模板，
 *           区分单文件底模（含 __CHECKPOINT__）与分离式底模（含 __UNET__）。
 * 【主流程位置】历史遗留：早年后端靠「模板文本替换占位符」提交；现在模块 7 的
 *              WorkflowGraph + WorkflowCompiler（节点图 → API JSON）已接管，模块 6
 *              ComfyUIBackend 不再调用本类——当前 src 内没有调用方（README 注明
 *              「旧 WorkflowLibrary 只用来读旧模板作对照，不再参与提交」）。
 * 【课程知识点】Files.list 目录流 + try-with-resources 自动关闭、LinkedHashMap 保插入顺序、
 *              静态内部类 Spec 值对象、防御式加载（单文件读失败跳过、不崩整体）。
 * 【建议读法】loadAll()（怎么读目录）→ Spec（一个模板是什么、isUnet 怎么判断）
 *              → all() / get() / size()（只读查询）。
 *
 * 两种模板对应两类底模：
 *   - 含 __CHECKPOINT__  -> 单文件底模（CheckpointLoaderSimple），如 SDXL
 *   - 含 __UNET__        -> 分离式底模（UNETLoader + CLIPLoader + VAELoader），如 Anima 2.9B
 * 想换工作流（加 LoRA、加高清修复）只要往这个目录里丢一个新的 API 格式 json。
 */
public class WorkflowLibrary {

    /**
     * 一个工作流模板（不可变值对象）：name = 文件名去掉 .json，file = 来源文件路径，
     * template = JSON 原文（含 __UNET__ / __CHECKPOINT__ 等占位符，旧方案提交时做文本替换）。
     */
    public static class Spec {
        private final String name;     // 模板名（文件名去 .json），也是 get(name) 的键
        private final Path file;       // 来源文件路径（排错/日志用）
        private final String template; // JSON 原文（API 格式，含占位符）

        /** 包级构造：只由 loadAll() 读文件时 new；字段全 final，构造后不可变。 */
        Spec(String name, Path file, String template) {
            this.name = name;
            this.file = file;
            this.template = template;
        }

        // ── 以下三个是琐碎 getter：模板名 / 来源文件路径 / JSON 原文 ──
        public String getName() {
            return name;
        }

        public Path getFile() {
            return file;
        }

        public String getTemplate() {
            return template;
        }

        /**
         * 分离式底模（UNETLoader）还是单文件底模（CheckpointLoaderSimple）。
         * 判断很直接：模板文本里含 __UNET__ 占位符就是分离式。
         */
        public boolean isUnet() {
            return template.contains("__UNET__");
        }

        /** 展示名 + 底模类型，供日志/列表显示。 */
        @Override
        public String toString() {
            return name + (isUnet() ? "（UNET 分离式）" : "（单文件 checkpoint）");
        }
    }

    // 模板名 → 模板；LinkedHashMap 保加载顺序（loadAll 按文件名排序后放入）
    private final Map<String, Spec> specs = new LinkedHashMap<>();

    /**
     * 清空并重新加载 dir 下全部 .json 模板（API 格式）。
     * 防御式加载：目录不存在只告警并保留空库；单个文件读失败跳过该文件；
     * 目录流失败记错误日志——都不向外抛异常。
     * 调用方：当前生产代码无调用方（遗留接口，保留供读旧模板作对照）；若启用，装配时调一次。
     */
    public void loadAll(Path dir) {
        // ── 第 1 步：清空旧数据；目录不存在就告警返回（空库不崩）──
        specs.clear();
        if (!Files.isDirectory(dir)) {
            Log.warn("工作流目录不存在：%s", dir);
            return;
        }
        try {
            // ── 第 2 步：列出目录里的 .json 并按路径排序（try-with-resources 自动关目录流）──
            List<Path> files = new ArrayList<>();
            try (var stream = Files.list(dir)) {
                stream.filter(p -> p.toString().endsWith(".json")).sorted().forEach(files::add);
            }
            // ── 第 3 步：逐个读入 map：名字 = 文件名去 .json；单文件失败跳过，不影响其它 ──
            for (Path file : files) {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    String fileName = file.getFileName().toString();
                    String name = fileName.substring(0, fileName.length() - ".json".length()); // 只去末尾后缀，不误删文件名中间的 ".json"
                    specs.put(name, new Spec(name, file, text));
                } catch (IOException e) {
                    Log.warn("读取工作流失败 %s：%s", file.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            Log.error("扫描工作流目录失败：%s", e.getMessage());
        }
        // ── 第 4 步：汇总日志（列出已加载的模板名）──
        Log.info("工作流加载完成：%s", specs.keySet());
    }

    /** 全部模板（防御性副本：调用方增删不影响内部仓库）；顺序 = 加载顺序。 */
    public List<Spec> all() {
        return new ArrayList<>(specs.values());
    }

    /** 按名字（文件名去 .json）查模板；不存在返回 null。 */
    public Spec get(String name) {
        return specs.get(name);
    }

    /** 已加载的模板数量。 */
    public int size() {
        return specs.size();
    }
}
