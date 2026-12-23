package animlite.workflow;

/**
 * 端口类型。第一版由固定槽位自动连线；显式 edges 只做结构与类型校验（为将来画布预留）。
 */
public enum PortType {
    MODEL,
    CLIP,
    VAE,
    CONDITIONING,
    LATENT,
    IMAGE,
    TEXT,
    INT,
    FLOAT
}
