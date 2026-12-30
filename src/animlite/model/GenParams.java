package animlite.model;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】生成参数值对象：宽高 / 步数 / CFG / 种子，带默认值、合法性校验（validate）
 *           与「-1 即随机」的种子落地逻辑（effectiveSeed）。
 * 【主流程位置】上游：模块 3 CharacterRepository#fromJson 用角色卡 JSON 的 params 覆写默认值、
 *              模块 11 MainFrame#collectParams 从界面控件收集；
 *              下游：模块 4 PromptComposer#compose 先调 validate() 再打包进 PromptBundle，
 *              模块 6/7 后端与节点图编译消费宽高 / 步数 / CFG / seed。
 * 【课程知识点】可变 POJO + 方法重载（两个构造器）、防御式校验（抛 IllegalArgumentException）、
 *              三目运算符、Math.random 随机区间换算。
 * 【建议读法】字段默认值（为什么是这些数）→ validate()（校验规则）→ effectiveSeed()（种子语义）。
 *
 * <p>生成参数：尺寸、采样步数、CFG、随机种子。
 * 默认值按「蒸馏/快速底模」的常规配法：10 步 / CFG 1.0（2026-12-24 从 20/5.0 调整）。
 * 非蒸馏底模可在角色卡的 "params" 里覆盖成 20-30 步 / CFG 4-7。</p>
 */
public class GenParams {

    // 默认值按「蒸馏/快速底模」的常规配法：10 步 / CFG 1.0（2026-12-24 从 20/5.0 调整）。
    // 非蒸馏底模可在角色卡的 "params" 里覆盖成 20-30 步 / CFG 4-7。
    private int width = 832;     // 宽：8 的倍数（潜空间 8 倍下采样的硬约束，见 validate）
    private int height = 1216;   // 高：832x1216 是竖构图常用尺寸
    private int steps = 10;      // 采样步数：蒸馏底模 10 步足够
    private double cfg = 1.0;    // CFG 引导强度：蒸馏底模配 1.0
    private long seed = -1L;     // 种子：-1 是「随机」哨兵值，提交时才落地成具体数字

    /** 无参构造：全用上面的默认值（角色卡未写 params 时的兜底）。 */
    public GenParams() {
    }

    /**
     * 全参构造：调用方显式给定五个参数。
     * 调用方：模块 1 Main#runSelftest、模块 11 MainFrame#collectParams / ConsoleMenu（从卡默认值或界面控件复制）。
     * 注意：构造时不校验——校验统一推迟到 validate()，由编排 / 提交前的调用方触发。
     */
    public GenParams(int width, int height, int steps, double cfg, long seed) {
        this.width = width;
        this.height = height;
        this.steps = steps;
        this.cfg = cfg;
        this.seed = seed;
    }

    /** 琐碎 getter/setter 一组（width / height / steps / cfg / seed）：直接读写字段，无校验；合法性由 validate() 统一把关。 */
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

    /**
     * 实际提交时用的种子：-1 表示随机。
     * seed >= 0 原样返回（可复现）；否则在 [0, 1_000_000_000) 里随机取一个，每次调用都重新随机（不缓存）。
     * 调用方：WorkflowSelfTest 断言随机区间；当前出图主流程的随机落地在模块 7 CompileContext#effectiveSeed
     * （同区间、用 ThreadLocalRandom），本方法是参数层的等价实现。
     */
    public long effectiveSeed() {
        // Math.random() ∈ [0,1) → 乘 1e9 取整得 [0,1e9)；三目先判「非负即原样」
        return seed >= 0 ? seed : (long) (Math.random() * 1_000_000_000L);
    }

    /**
     * 参数合法性校验，不合法时抛 IllegalArgumentException，由调用方决定提示或中止。
     * 调用方：模块 4 PromptComposer#compose（编排前）、模块 11 MainFrame#collectParams（提交前）。
     * 规则：宽高为正且 8 的倍数（潜空间下采样约束）、步数 1-100、CFG 0-30；
     * seed 不校验（任意 long 合法，-1 是随机哨兵）。异常消息带当前值，方便界面直接展示。
     */
    public void validate() {
        // 宽：正数 + 8 的倍数（% 8 取模判整除）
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

    /** 日志 / 自检打印用：「宽x高 / steps=… / cfg=… / seed=…」一行摘要。 */
    @Override
    public String toString() {
        return width + "x" + height + " / steps=" + steps + " / cfg=" + cfg + " / seed=" + seed;
    }
}
