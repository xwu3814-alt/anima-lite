package animlite.model;

/** 生成参数：尺寸、采样步数、CFG、随机种子。 */
public class GenParams {

    // 默认值按「蒸馏/快速底模」的常规配法：10 步 / CFG 1.0（2026-12-24 从 20/5.0 调整）。
    // 非蒸馏底模可在角色卡的 "params" 里覆盖成 20-30 步 / CFG 4-7。
    private int width = 832;
    private int height = 1216;
    private int steps = 10;
    private double cfg = 1.0;
    private long seed = -1L;

    public GenParams() {
    }

    public GenParams(int width, int height, int steps, double cfg, long seed) {
        this.width = width;
        this.height = height;
        this.steps = steps;
        this.cfg = cfg;
        this.seed = seed;
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        this.height = height;
    }

    public int getSteps() {
        return steps;
    }

    public void setSteps(int steps) {
        this.steps = steps;
    }

    public double getCfg() {
        return cfg;
    }

    public void setCfg(double cfg) {
        this.cfg = cfg;
    }

    public long getSeed() {
        return seed;
    }

    public void setSeed(long seed) {
        this.seed = seed;
    }

    /** 实际提交时用的种子：-1 表示随机。 */
    public long effectiveSeed() {
        return seed >= 0 ? seed : (long) (Math.random() * 1_000_000_000L);
    }

    /** 参数合法性校验，不合法时抛 IllegalArgumentException，由调用方决定提示或中止。 */
    public void validate() {
        if (width <= 0 || width % 8 != 0) {
            throw new IllegalArgumentException("宽必须是正数且为 8 的倍数，当前：" + width);
        }
        if (height <= 0 || height % 8 != 0) {
            throw new IllegalArgumentException("高必须是正数且为 8 的倍数，当前：" + height);
        }
        if (steps <= 0 || steps > 100) {
            throw new IllegalArgumentException("步数必须在 1-100 之间，当前：" + steps);
        }
        if (cfg < 0 || cfg > 30) {
            throw new IllegalArgumentException("CFG 必须在 0-30 之间，当前：" + cfg);
        }
    }

    @Override
    public String toString() {
        return width + "x" + height + " / steps=" + steps + " / cfg=" + cfg + " / seed=" + seed;
    }
}
