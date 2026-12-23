package animlite.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * 调用 Node 导出脚本刷新角色库快照：tools/sync_anima_library.js。
 *
 * Java 本身不读 Anima 的 YAML：导出脚本读 char_loader 后写
 * data/library/characters.json；本类只负责「用 ProcessBuilder 跑一下脚本」。
 * 没有 Node / 没有 Anima 目录时返回失败信息，不抛异常。
 */
public final class LibrarySync {

    public static final class Result {
        private final boolean ok;
        private final String output;

        Result(boolean ok, String output) {
            this.ok = ok;
            this.output = output == null ? "" : output;
        }

        public boolean isOk() { return ok; }
        public String getOutput() { return output; }
    }

    private LibrarySync() {
    }

    public static boolean isAvailable(Path root) {
        return Files.isRegularFile(root.resolve("tools").resolve("sync_anima_library.js"));
    }

    public static Result run(Path root, Path animaRoot) {
        Path script = root.resolve("tools").resolve("sync_anima_library.js");
        if (!Files.isRegularFile(script)) {
            return new Result(false, "找不到导出脚本：" + script);
        }
        ProcessBuilder pb = new ProcessBuilder(
            "node",
            "tools/sync_anima_library.js",
            "--anima=" + animaRoot.toString(),
            "--out=data/library");
        pb.directory(root.toFile());
        pb.redirectErrorStream(true);
        try {
            Process process = pb.start();
            String output;
            try (InputStream in = process.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            boolean finished = process.waitFor(120, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new Result(false, "导出脚本超时（>120s）；" + tail(output, 1000));
            }
            int code = process.exitValue();
            return new Result(code == 0, tail(output, 2000));
        } catch (IOException e) {
            return new Result(false, "调用 node 失败（确认已安装 Node.js 18+ 且在 PATH 中）：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(false, "导出被中断");
        }
    }

    private static String tail(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(s.length() - max);
    }
}
