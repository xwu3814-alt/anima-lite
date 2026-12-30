package animlite.exception;

/**
 * ═══ 模块 3 · 数据模型与角色库 ═══
 *
 * 【一句话】角色卡解析失败的受检异常：单张卡读坏 / JSON 非法 / 缺 id 时抛出，
 *           调用方据此「跳过这一张、继续加载其余」，而不是让整个角色库崩掉。
 * 【主流程位置】抛出方：模块 3 CharacterRepository#loadOne（读取 / JSON 格式错误）、#fromJson（缺 id）；
 *              接住方：CharacterRepository#loadFolder / #loadLibrary 逐卡 catch，跳过坏卡并告警计数。
 * 【课程知识点】受检异常（extends Exception：调用方必须显式处理）、异常链（cause 保留原始异常）、
 *              serialVersionUID 序列化兼容。
 * 【建议读法】两个构造器（带 cause 的异常链用法）→ 去 CharacterRepository#loadFolder 看「跳过坏卡」怎么接。
 *
 * <p>角色卡 / 场景配置解析失败时抛出；调用方可跳过该文件，继续加载其余卡片。
 * （「场景配置」是旧版场景预设时期的遗留说法；2026-12-24 删除场景预设后，当前只用于角色卡。）</p>
 */
public class CardParseException extends Exception {

    private static final long serialVersionUID = 1L; // 序列化版本号：异常可序列化，显式声明避免 JVM 自动计算导致兼容问题

    /** 只带中文消息的构造。调用方：模块 3 CharacterRepository#fromJson（缺 id 等业务校验失败）。 */
    public CardParseException(String message) {
        super(message);
    }

    /**
     * 带原因的构造（异常链）：把底层 IOException / RuntimeException 包成业务异常，
     * 同时保留原始异常供排错（getCause 可追溯）。调用方：模块 3 CharacterRepository#loadOne。
     */
    public CardParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
