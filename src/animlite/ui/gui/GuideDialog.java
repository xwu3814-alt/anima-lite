package animlite.ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Frame;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

/** 使用引导（GUI）：第一次用的人照着三步走。内容与 docs/角色库模块-功能说明与实现思路.md 对应。 */
public final class GuideDialog {

    private GuideDialog() {
    }

    private static final String HTML =
        "<html><body style='font-family:Microsoft YaHei;font-size:12px;margin:8px'>"
        + "<h2>AnimaLite 使用引导</h2>"
        + "<h3>三步出图</h3>"
        + "<ol>"
        + "<li><b>左侧选角色</b>：支持搜中文名 / 英文名 / 作品 / 标签。</li>"
        + "<li><b>右侧调参数、写创作词</b>：宽高、步数、CFG、种子；场景/光照/构图/动作/表情都写在「创作词」"
        + "（中文草稿可点「润色…」让 LLM 扩写为英文标签），不设场景预设。</li>"
        + "<li><b>点「提交任务」</b>：下方任务队列显示进度；完成后「产物」列是图片路径。</li>"
        + "</ol>"
        + "<h3>润色 · 词库 · 模型 · 工作流</h3>"
        + "<ul>"
        + "<li><b>润色…</b>（创作词旁）：调 LLM 把中文/英文草稿扩写成英文标签建议；只润色创作层，"
        + "采用后才写回文本框，不自动提交。效果不够可看「提示词」菜单里的模型状态。</li>"
        + "<li><b>提示词 → 提示词库…</b>：中文搜索 904 条本地词条，可按分类/收藏筛选；"
        + "「加入正面 / 加入负面」只是把 tag 追加到创作词，不会改角色身份。也可以新增/编辑/删除/恢复备份。</li>"
        + "<li><b>模型 → 本地模型库…</b>：扫描 ComfyUI/models（不靠服务器列表），每 20 秒检查一次变化；"
        + "「底模」下拉就是本地 UNET。提交前若模型不存在，会中文提示而不是 400。</li>"
        + "<li><b>工作流 → 节点与编译预览…</b>：查看当前启用的节点和编译出的 ComfyUI API JSON（只读预览，不提交）。</li>"
        + "<li><b>图生图</b>：右侧「出图模式」→「图生图设置…」选底图、手选 denoise（越小越接近原图，1.00 等同文生图）；"
        + "底图经 VAEEncode 转 latent 后重绘，可在同一窗口恢复文生图。</li>"
        + "<li><b>角色预览</b>：选中角色时右侧 refcard 旁显示标准预览缩略图（data/previews/），点击看大图。</li>"
        + "<li><b>任务 → 预览选中产物…（或双击任务行）</b>：查看 out/ 下的任务产物图片。</li>"
        + "<li><b>工作流 → 模型放大 2x + 对比合成（演示）</b>：启用后提交，ComfyUI 会用 CR Simple Image Compare "
        + "生成并排的 BEFORE / AFTER 对比图（需要 Comfyroll 扩展）。</li>"
        + "</ul>"
        + "<h3>角色库从哪来</h3>"
        + "<p>左侧角色来自 <b>Anima 角色库快照</b>（<code>data/library/characters.json</code>，只读）："
        + "分类只有外观 / 服装与触发词；预览图单独存放。快照由 <code>tools/sync_anima_library.js</code> 从 Anima 的 "
        + "<code>character-db</code> 导出。</p>"
        + "<h3>refcard（角色参考卡）</h3>"
        + "<p>右侧详情就是 refcard：名字、作品、触发词、外观标签、服装标签。"
        + "提交时的提示词身份块只从 refcard 取，不能手改身份；用户只能加创作层标签。</p>"
        + "<h3>采集新角色</h3>"
        + "<p>菜单「数据 → 采集新角色（自动整理并入库）…」：填角色名/作品 → 自动查 Danbooru 的 tags / posts / wiki"
        + " → 规则归类（配了 LLM 时再由模型整理）→ 核对草稿 → 保存到本地角色库。"
        + "保存位置是 <code>data/cards/local_*.json</code>，不需要 Anima 后端、Python 或 Node；自动采集需要联网。</p>"
        + "<p>不采集也能加：菜单「数据 → 手动新增角色…」填空白表单后保存；保存前用和自动采集相同的"
        + "标签检查（格式、词表、外观/服装归类、本地词库未收录提示），可先点「检查标签」看建议。</p>"
        + "<p>可选进阶：本机有完整 Anima 大项目时，菜单「从 Anima 后端采集（可选）…」仍可走四源采集流程"
        + "（需要 <code>backend :8000</code> 与 Node 导出脚本）。</p>"
        + "<h3>在线 / 离线</h3>"
        + "<p>默认会探测 <code>http://127.0.0.1:8188</code> 的 ComfyUI：在线=真出图；后台线程探测不到就自动回退 "
        + "<b>Mock 离线</b>（只生成占位图）。状态栏「后端」会写明当前是哪一个。</p>"
        + "<h3>常见问题</h3>"
        + "<ul>"
        + "<li>提示「没有找到角色库快照」：先运行 <code>sync_library.bat</code>，或「数据 → 重新加载角色库」。</li>"
        + "<li>自动采集失败：检查能否访问 danbooru.donmai.us，换英文名或手填标签；离线可用「手动新增角色…」。"
        + "选 Anima 后端采集连不上时，先启动 <code>backend</code>（<code>http://127.0.0.1:8000</code>）。</li>"
        + "<li>提交成功但产物是占位图：当前是 Mock 离线后端；启动 ComfyUI 后重开。</li>"
        + "<li>换了模型参数不对：看 README 的「换底模 / 参数」表（turbo 8 步 / 非蒸馏 20–30 步）。</li>"
        + "<li>润色失败：检查 <code>data/settings.json → llm</code>（本机 gitignore）或 <code>ANIMLITE_LLM_*</code> 环境变量；"
        + "没有配置时会显示中文提示，不会崩。</li>"
        + "</ul>"
        + "<p style='color:#777'>更完整的模块设计与实现思路见 "
        + "<code>docs/角色库模块-功能说明与实现思路.md</code>、<code>docs/整体设计-节点化工作流.md</code>。</p>"
        + "</body></html>";

    public static void show(Frame owner) {
        JDialog dialog = new JDialog(owner, "AnimaLite 使用引导", true);
        JEditorPane pane = new JEditorPane("text/html", HTML);
        pane.setEditable(false);
        pane.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(pane);
        scroll.setPreferredSize(new Dimension(760, 560));
        scroll.setBorder(BorderFactory.createEmptyBorder());

        JButton close = new JButton("知道了");
        close.addActionListener(e -> dialog.dispose());
        JPanel bottom = new JPanel();
        bottom.add(close);

        dialog.setLayout(new BorderLayout());
        dialog.add(scroll, BorderLayout.CENTER);
        dialog.add(bottom, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }
}
