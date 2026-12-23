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
 * 工作流仓库：data/workflows/*.json 里放着「API 格式」的工作流模板。
 *
 * 两种模板对应两类底模：
 *   - 含 __CHECKPOINT__  -> 单文件底模（CheckpointLoaderSimple），如 SDXL
 *   - 含 __UNET__        -> 分离式底模（UNETLoader + CLIPLoader + VAELoader），如 Anima 2.9B
 * 想换工作流（加 LoRA、加高清修复）只要往这个目录里丢一个新的 API 格式 json。
 */
public class WorkflowLibrary {

    /** 一个工作流模板。 */
    public static class Spec {
        private final String name;
        private final Path file;
        private final String template;

        Spec(String name, Path file, String template) {
            this.name = name;
            this.file = file;
            this.template = template;
        }

        public String getName() {
            return name;
        }

        public Path getFile() {
            return file;
        }

        public String getTemplate() {
            return template;
        }

        /** 分离式底模（UNETLoader）还是单文件底模（CheckpointLoaderSimple）。 */
        public boolean isUnet() {
            return template.contains("__UNET__");
        }

        @Override
        public String toString() {
            return name + (isUnet() ? "（UNET 分离式）" : "（单文件 checkpoint）");
        }
    }

    private final Map<String, Spec> specs = new LinkedHashMap<>();

    public void loadAll(Path dir) {
        specs.clear();
        if (!Files.isDirectory(dir)) {
            Log.warn("工作流目录不存在：%s", dir);
            return;
        }
        try {
            List<Path> files = new ArrayList<>();
            try (var stream = Files.list(dir)) {
                stream.filter(p -> p.toString().endsWith(".json")).sorted().forEach(files::add);
            }
            for (Path file : files) {
                try {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    String name = file.getFileName().toString().replace(".json", "");
                    specs.put(name, new Spec(name, file, text));
                } catch (IOException e) {
                    Log.warn("读取工作流失败 %s：%s", file.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            Log.error("扫描工作流目录失败：%s", e.getMessage());
        }
        Log.info("工作流加载完成：%s", specs.keySet());
    }

    public List<Spec> all() {
        return new ArrayList<>(specs.values());
    }

    public Spec get(String name) {
        return specs.get(name);
    }

    public int size() {
        return specs.size();
    }
}
