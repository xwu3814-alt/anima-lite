package animlite.exception;

/** 角色卡 / 场景配置解析失败时抛出；调用方可跳过该文件，继续加载其余卡片。 */
public class CardParseException extends Exception {

    private static final long serialVersionUID = 1L;

    public CardParseException(String message) {
        super(message);
    }

    public CardParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
