package animlite.ui.gui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.border.MatteBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;

/**
 * ═══ 模块 11 · 界面 ═══
 *
 * 【一句话】全界面的「样式工厂」：统一配色、字体、圆角卡片、扁平按钮、表格斑马纹和胶囊标签，
 *           MainFrame 等界面类只管调这里的静态方法拿组件，不自己拼颜色字号。
 * 【主流程位置】上游：GuiApp / Frameshot（--snapshot）启动时先 install() 装全局外观；
 *              随后 MainFrame 搭界面时逐处调用 button()/card()/table()/pill() 等工厂方法。
 *              本类只做视觉层，不碰业务数据——换肤只改这一个文件。
 * 【课程知识点】Swing UIManager 全局默认值、Graphics2D 自绘（抗锯齿/圆角/渐变）、
 *              匿名内部类重写 paintComponent、TableCellRenderer 渲染器机制、Scrollable 接口。
 * 【建议读法】先看顶部色板常量 → install()（全局默认怎么铺）→ button()/FlatButton（自绘按钮，
 *              最典型的 paintComponent 例子）→ table() + ZebraRenderer（表格 MVC 的 V 端）
 *              → card()/scroll()/column()（容器三件套）→ 其余小工厂按需看。
 *
 * <p>注意：这里只做「视觉层」，不碰任何业务逻辑；组件仍是标准 Swing 组件，
 * 因此可用性、事件和测试都不受影响。</p>
 */
public final class Theme {

    // ── 色板：全项目唯一的颜色出处（十六进制 RGB），界面各处只引用这些常量 ──
    public static final Color BG = new Color(0xF2F5F9);          // 窗口底色：极浅蓝灰
    public static final Color CARD = Color.WHITE;                // 卡片底：纯白
    public static final Color NAVY = new Color(0x0F172A);        // 顶栏深蓝（近黑）
    public static final Color NAVY_SOFT = new Color(0x1E293B);   // 深蓝的柔和版
    public static final Color INK = new Color(0x1E293B);         // 正文墨色（深灰蓝）
    public static final Color MUTED = new Color(0x64748B);       // 次要文字：中灰
    public static final Color FAINT = new Color(0x94A3B8);       // 更弱的提示文字（占位符等）
    public static final Color ACCENT = new Color(0x2563EB);      // 主题蓝：主按钮/选中/链接
    public static final Color ACCENT_HOVER = new Color(0x3B82F6);// 主题蓝悬停态（亮一档）
    public static final Color ACCENT_DARK = new Color(0x1D4ED8); // 主题蓝按下态（暗一档）
    public static final Color ACCENT_SOFT = new Color(0xE8F0FE); // 主题蓝的浅底（选中行/胶囊底）
    public static final Color BORDER = new Color(0xE2E8F0);      // 常规描边：浅灰
    public static final Color BORDER_SOFT = new Color(0xEEF2F7); // 更浅的描边（禁用态等）
    public static final Color ROW_ALT = new Color(0xF8FAFC);     // 表格斑马纹的偶数行底色
    public static final Color SUCCESS = new Color(0x059669);     // 成功绿
    public static final Color SUCCESS_SOFT = new Color(0xD1FAE5);// 成功绿的浅底
    public static final Color WARN = new Color(0xB45309);        // 警告橙棕
    public static final Color WARN_SOFT = new Color(0xFEF3C7);   // 警告的浅底

    private static final String FAMILY = pickFamily(); // 全局字体族：类加载时探测一次，之后所有 font() 共用
    private static boolean installed;                  // install() 幂等标记：全局外观只装一次

    private Theme() {
        // 私有构造：纯静态工具类，不允许被 new（与 Main 同款惯例）。
    }

    // ------------------------------------------------------------------ 字体

    /**
     * 挑一个本机存在的中文字体族：优先微软雅黑（Windows 自带、中文渲染好），
     * 都没有就退回 Java 逻辑字体 SansSerif（跨平台兜底，不会因缺字体抛异常）。
     * 只在类加载时被 FAMILY 常量调一次。
     */
    private static String pickFamily() {
        // GraphicsEnvironment 能列出本机安装的全部字体族名
        java.util.List<String> names = Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment()
            .getAvailableFontFamilyNames());
        for (String candidate : new String[] {"Microsoft YaHei UI", "Microsoft YaHei", "微软雅黑"}) {
            if (names.contains(candidate)) {
                return candidate; // 按优先级取第一个命中的
            }
        }
        return Font.SANS_SERIF;
    }

    /**
     * 统一字体入口：所有组件的字号都从这里拿，保证全局一致。
     * 调用方：本类各工厂方法 + MainFrame 里需要特殊字号的地方。
     * @param style Font.PLAIN / BOLD / ITALIC 等样式常量
     * @param size  字号（float，支持 12.5f 这类半号）
     */
    public static Font font(int style, float size) {
        // deriveFont：基于已有 Font 派生新样式/字号，比每次 new Font 更省（复用字体族解析结果）
        return new Font(FAMILY, style, 12).deriveFont(style, size);
    }

    // ------------------------------------------------------------------ 全局

    /**
     * 安装全局外观：系统 LookAndFeel + 本项目配色/字体默认值。
     * 调用方：GuiApp 启动、Frameshot 截图前；重复调用无副作用（installed 挡着）。
     * 失败行为：LookAndFeel 设置失败就吞掉异常保持默认外观，自定义组件仍生效，不影响启动。
     */
    public static void install() {
        if (installed) {
            return; // 幂等：第二次进来直接走人
        }
        installed = true;
        try {
            // 系统外观（Windows 上是 Windows L&F）：让滚动条/对话框等原生部件贴近系统风格
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // 保持默认外观，下面的自定义组件仍然生效
        }
        // ── UIManager.put：往全局默认表里塞键值，之后新建的组件自动取这些默认 ──
        UIManager.put("control", BG);          // 面板等控件底色
        UIManager.put("info", Color.WHITE);    // 工具提示底色
        UIManager.put("text", INK);            // 文本类组件前景
        UIManager.put("Table.showGrid", Boolean.FALSE);            // 表格默认不画网格线
        UIManager.put("Table.intercellSpacing", new Dimension(0, 0)); // 单元格间距归零
        UIManager.put("Table.selectionBackground", ACCENT_SOFT);   // 选中行浅蓝底
        UIManager.put("Table.selectionForeground", INK);
        UIManager.put("TableHeader.background", ROW_ALT);          // 表头浅灰底
        UIManager.put("TableHeader.foreground", MUTED);
        UIManager.put("MenuBar.background", CARD);                 // 菜单栏白底
        UIManager.put("MenuBar.foreground", INK);
        UIManager.put("Menu.foreground", INK);
        UIManager.put("Menu.selectionBackground", ACCENT_SOFT);
        UIManager.put("MenuItem.foreground", INK);
        UIManager.put("MenuItem.selectionBackground", ACCENT_SOFT);
        UIManager.put("PopupMenu.background", CARD);               // 右键弹出菜单白底
        UIManager.put("TabbedPane.selected", CARD);                // 选中标签页白底
        UIManager.put("TabbedPane.background", BG);

        // ── 批量统一字体：把几乎所有组件类的 *.font 键都设成同一基础字体 ──
        String[] keys = {"Button.font", "ToggleButton.font", "RadioButton.font", "CheckBox.font",
            "ComboBox.font", "Label.font", "MenuBar.font", "Menu.font", "MenuItem.font",
            "PopupMenu.font", "OptionPane.font", "Panel.font", "ScrollPane.font",
            "Viewport.font", "TabbedPane.font", "Table.font", "TableHeader.font",
            "TextField.font", "TextArea.font", "TitledBorder.font", "ToolTip.font",
            "Spinner.font", "FormattedTextField.font", "CheckBoxMenuItem.font",
            "RadioButtonMenuItem.font"};
        Font base = font(Font.PLAIN, 12f);
        for (String key : keys) {
            UIManager.put(key, base);
        }
        UIManager.put("ToolTip.font", font(Font.PLAIN, 12f));   // 提示文字常规体
        UIManager.put("TableHeader.font", font(Font.BOLD, 12f)); // 表头加粗，和正文区分
    }

    // ------------------------------------------------------------------ 基础组件

    /**
     * 小标题（全大写感的中文 label，代替 TitledBorder）。
     * 调用方：card() 的标题行、MainFrame 各分区标题。
     */
    public static JLabel sectionTitle(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.BOLD, 12.5f));
        label.setForeground(new Color(0x334155)); // 比正文略深的 slate 灰，突出层级
        return label;
    }

    /** 弱化说明文字（灰色小字）：表单提示、统计口径说明等。调用方：MainFrame 各处辅助文案。 */
    public static JLabel muted(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.PLAIN, 11.5f));
        label.setForeground(MUTED);
        return label;
    }

    /**
     * 圆角描边标签（做状态/来源的小胶囊）。
     * 调用方：MainFrame 顶栏状态胶囊、角色详情里的来源/形态标记。
     * @param background 胶囊底色（如 SUCCESS_SOFT / ACCENT_SOFT）
     * @param foreground 文字色（与底色配套，如 SUCCESS / ACCENT）
     */
    public static JLabel pill(String text, Color background, Color foreground) {
        // 匿名子类重写 paintComponent：先自绘圆角底，再让父类画文字——标准 Swing 自绘套路
        JLabel label = new JLabel(text, SwingConstants.CENTER) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                // g.create() 复制一份画笔：改抗锯齿/颜色不会污染传进来的原始 Graphics
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); // 圆角抗锯齿
                g2.setColor(background);
                // 圆角半径取组件高度 → 两端变成半圆，整体是「胶囊」形
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(),
                    getHeight(), getHeight()));
                g2.dispose(); // 释放副本画笔资源
                super.paintComponent(g); // 文字交给 JLabel 原逻辑画在胶囊上面
            }
        };
        label.setFont(font(Font.BOLD, 11f));
        label.setForeground(foreground);
        label.setBorder(new EmptyBorder(3, 10, 3, 10)); // 内边距撑出胶囊的左右留白
        label.setOpaque(false); // 关掉默认矩形底，否则会盖住自绘圆角外的四角
        return label;
    }

    // ------------------------------------------------------------------ 按钮

    /** 按钮三档：PRIMARY 主操作（蓝底白字）/ SECONDARY 次操作（白底描边）/ GHOST 幽灵（贴底蓝字）。 */
    public enum Kind { PRIMARY, SECONDARY, GHOST }

    /**
     * 扁平圆角按钮：主操作蓝底白字，次操作白底描边。
     * 调用方：MainFrame 的提交/刷新/润色等所有按钮。返回的仍是标准 JButton，addActionListener 照常用。
     */
    public static JButton button(String text, Kind kind) {
        return new FlatButton(text, kind);
    }

    /**
     * 自绘按钮实现：关掉 Swing 默认绘制，用 paintComponent 画圆角底 + 三态变色。
     * hover/press 两个布尔由鼠标监听维护，repaint() 触发重绘。
     */
    private static final class FlatButton extends JButton {
        private static final long serialVersionUID = 1L;
        private final Kind kind;   // 档位决定配色方案
        private boolean hover;     // 鼠标是否悬停
        private boolean press;     // 鼠标是否按下

        FlatButton(String text, Kind kind) {
            super(text);
            this.kind = kind;
            setFont(font(Font.BOLD, 12f));
            // 文字色按档位：主操作白字、幽灵蓝字、次操作墨字
            setForeground(kind == Kind.PRIMARY ? Color.WHITE : (kind == Kind.GHOST ? ACCENT : INK));
            setContentAreaFilled(false); // 关默认内容区填充（否则画出系统风格的方底）
            setBorderPainted(false);     // 关默认边框绘制
            setFocusPainted(false);      // 关焦点虚线框（扁平风格不需要）
            setOpaque(false);            // 透明背景，四角露出父容器底色
            setRolloverEnabled(true);    // 启用 rollover 模型（配合悬停效果）
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); // 手型光标暗示可点
            setBorder(new EmptyBorder(8, 16, 8, 16)); // 内边距：上下 8 左右 16，撑出按钮体量
            // ── 鼠标监听只维护状态位 + repaint，真正的变色在 paintComponent 里 ──
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    press = false; // 移出时连按下态一起清掉，避免「按着拖出去」卡在深色
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    press = true;
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    press = false;
                    repaint();
                }
            });
        }

        /** 自绘核心：按 档位 × 启用 × 按下 × 悬停 选底色，画圆角矩形，再让父类画文字。 */
        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create(); // 副本画笔，改完即弃
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // ── 选色：三元链优先级 禁用 > 按下 > 悬停 > 常态 ──
            Color fill;
            if (kind == Kind.PRIMARY) {
                fill = !isEnabled() ? new Color(0xB9C7E4)          // 禁用：褪色的蓝灰
                    : press ? ACCENT_DARK : hover ? ACCENT_HOVER : ACCENT;
            } else if (kind == Kind.GHOST) {
                fill = press ? ACCENT_SOFT : hover ? new Color(0xF1F5FF) : BG; // 幽灵平时与窗口同色
            } else {
                fill = !isEnabled() ? new Color(0xF1F5F9)
                    : press ? new Color(0xE2E8F0) : hover ? new Color(0xF8FAFC) : Color.WHITE;
            }
            g2.setColor(fill);
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 10, 10)); // 10px 圆角
            if (kind == Kind.SECONDARY) {
                // 次操作补一圈 1px 描边；坐标偏移 0.5 是让 1px 线落在像素中心，避免发虚
                g2.setColor(isEnabled() ? BORDER : BORDER_SOFT);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 10, 10));
            }
            g2.dispose();
            if (kind == Kind.PRIMARY) {
                // 主按钮文字色随启停切换：禁用调浅；重新启用要恢复白色，否则会一直停在浅色
                setForeground(isEnabled() ? Color.WHITE : new Color(0xF1F5F9));
            }
            super.paintComponent(g); // 文字/图标仍由 JButton 原逻辑绘制
        }
    }

    // ------------------------------------------------------------------ 卡片

    /**
     * 圆角白卡片：浅描边 + 可选的标题行。
     * 调用方：MainFrame 把每个功能区（角色列表/参数/预览/任务表）包进一张 card。
     * @param title   标题文字；null/空白则不画标题行
     * @param content 卡片内容组件；null 则只要壳
     */
    public static JPanel card(String title, JComponent content) {
        // 匿名 JPanel 子类：自绘白底圆角 + 描边，布局用 BorderLayout（标题 NORTH、内容 CENTER）
        JPanel card = new JPanel(new BorderLayout(0, 8)) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(CARD);
                // 填充比组件小 1px，给描边留出位置
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth() - 1, getHeight() - 1, 14, 14));
                g2.setColor(BORDER);
                g2.setStroke(new BasicStroke(1f));
                // 描边再内缩 0.5px：1px 线压像素中心，圆角边缘干净不发虚
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 2, getHeight() - 2, 14, 14));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        card.setOpaque(false); // 透明底，让自绘圆角外的四角透出窗口底色
        card.setBorder(new EmptyBorder(6, 12, 6, 12)); // 卡片内边距
        // 放进纵向滚动列时，宽度跟随列宽
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE)); // BoxLayout 会卡 max 尺寸，放开它
        if (title != null && !title.isBlank()) {
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.add(sectionTitle(title), BorderLayout.WEST); // 标题靠左
            card.add(head, BorderLayout.NORTH);
        }
        if (content != null) {
            card.add(content, BorderLayout.CENTER);
        }
        return card;
    }

    // ------------------------------------------------------------------ 滚动/表格

    /**
     * 统一滚动 pane：无边框、白视口、只留纵向滚动条。
     * 调用方：MainFrame 包角色列表/任务表/长表单。
     */
    public static JScrollPane scroll(JComponent view) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setBorder(BorderFactory.createEmptyBorder()); // 去掉默认凸起边框
        scroll.getViewport().setBackground(Color.WHITE);     // 视口白底，内容不足时不露灰
        scroll.setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER); // 禁横向滚动
        scroll.getVerticalScrollBar().setUnitIncrement(18);  // 滚轮一格 18px，手感顺滑些
        scroll.getHorizontalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    /**
     * 纵向内容列：宽度跟随视口，高度按内容，放进 JScrollPane 用。
     * 调用方：MainFrame 左侧/右侧的卡片堆叠列（配合 scroll() 使用）。
     */
    public static JPanel column() {
        return new ScrollColumn();
    }

    /**
     * 实现 Scrollable 的纵向列：告诉 JScrollPane「宽度跟视口走、高度随内容涨」，
     * 这样卡片列永远撑满列宽、只在纵向出滚动条。BoxLayout.Y_AXIS 让卡片从上往下摞。
     */
    private static final class ScrollColumn extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        ScrollColumn() {
            setOpaque(false); // 透明，露出窗口底色
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS)); // 纵向盒式布局：逐个卡片往下排
        }

        /** 首选视口尺寸 = 内容首选尺寸（让滚动 pane 初始就按内容定大小）。 */
        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        /** 滚轮/箭头一格滚 18px（与 scroll() 的 unitIncrement 保持一致）。 */
        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 18;
        }

        /** PageUp/Down 或点滚动条空白：一次滚一整屏（可见区高度）。 */
        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return visibleRect.height;
        }

        /** true = 宽度始终等于视口宽：不出横向滚动条，卡片自动拉伸。 */
        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        /** false = 高度不跟视口：内容比视口高时才出纵向滚动条。 */
        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    /**
     * 表格统一样式：无网格、斑马行、加高行距、浅色表头。
     * 调用方：MainFrame 建好 JTable（配 CardTableModel / TaskTableModel）后调一次。
     * 这是表格 MVC 的 V 端化妆：数据仍在 TableModel 里，这里只改渲染。
     */
    public static void table(JTable table) {
        table.setRowHeight(30); // 行高 30：比默认 16 宽松，中文不挤
        table.setShowGrid(false);
        table.setShowHorizontalLines(false);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 0)); // 单元格无缝拼接，斑马纹才连贯
        table.setFillsViewportHeight(true); // 行数少时也把视口填满（空白区也是白底）
        table.setFont(font(Font.PLAIN, 12f));
        table.setForeground(INK);
        table.setBackground(Color.WHITE);
        table.setSelectionBackground(ACCENT_SOFT); // 选中行浅蓝
        table.setSelectionForeground(INK);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN); // 拉宽窗口时只伸缩最后一列
        table.setBorder(BorderFactory.createEmptyBorder());
        // ── 表头：换自定义渲染器 + 固定高度 + 禁拖动换序 ──
        JTableHeader header = table.getTableHeader();
        header.setDefaultRenderer(new HeaderRenderer());
        header.setPreferredSize(new Dimension(0, 34)); // 宽 0 = 不限宽，高 34
        header.setReorderingAllowed(false); // 禁止用户拖列头换序（列序与模型 getValueAt 绑定）
        header.setBorder(new MatteBorder(0, 0, 1, 0, BORDER)); // 只留底部 1px 分隔线
        header.setBackground(ROW_ALT);
        // 关键一行：给 Object 列装斑马渲染器——JTable 画每个格子前都会来问它要组件
        table.setDefaultRenderer(Object.class, new ZebraRenderer());
    }

    /**
     * 表头渲染器：浅灰底 + 加粗灰字 + 左对齐。
     * 由 JTableHeader 在画表头时回调（不是我们主动调）。
     */
    private static final class HeaderRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        HeaderRenderer() {
            setOpaque(true); // 必须不透明，否则底色画不出来
            setHorizontalAlignment(SwingConstants.LEFT);
            setBorder(new EmptyBorder(0, 8, 0, 8)); // 左右 8px 留白
        }

        /** 渲染器回调：返回「用来画这一格的组件」（这里就是渲染器自己，Swing 惯用单例复用）。 */
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                       boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            setText(value == null ? "" : value.toString());
            setFont(font(Font.BOLD, 12f));
            setForeground(MUTED);
            setBackground(ROW_ALT);
            return this;
        }
    }

    /**
     * 斑马纹单元格渲染器：奇偶行交替底色 + 选中高亮 + 任务状态列语义着色。
     * 由 JTable 画每个单元格时回调；一个实例服务全表所有格子（无状态复用，省内存）。
     */
    private static final class ZebraRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        ZebraRenderer() {
            setOpaque(true); // 不透明才能盖出斑马底色
            setBorder(new EmptyBorder(0, 8, 0, 8));
        }

        /** 渲染器回调：按行号/选中态/列号决定这一格的底色与字色，返回自身供 JTable 绘制。 */
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                       boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            setBorder(new EmptyBorder(0, 8, 0, 8)); // super 可能重置边框，这里补回内边距
            // 视图列号 → 模型列号：将来若允许列换序，语义判断仍认模型里的第 4 列
            int modelColumn = table.convertColumnIndexToModel(column);
            String text = value == null ? "" : value.toString();
            if (selected) {
                setBackground(ACCENT_SOFT); // 选中优先：整行浅蓝
                setForeground(INK);
            } else {
                setBackground(row % 2 == 0 ? Color.WHITE : ROW_ALT); // 斑马纹：偶数行白、奇数行浅灰
                setForeground(INK);
            }
            // 任务表第 4 列（状态）：成功绿 / 失败红 / 进行中蓝
            if (modelColumn == 3) {
                if ("成功".equals(text)) {
                    setForeground(new Color(0x0E7C4A));
                } else if ("失败".equals(text)) {
                    setForeground(new Color(0xB42318));
                } else if (text.startsWith("运行") || text.startsWith("排队")) {
                    setForeground(ACCENT);
                }
            }
            setFont(font(Font.PLAIN, 12f));
            return this;
        }
    }

    // ------------------------------------------------------------------ 输入框

    /**
     * 搜索框：圆角描边 + 占位提示。
     * 调用方：MainFrame 角色库搜索框（输入关键字喂给 CardTableModel#setKeyword）。
     * @param hint 空且失焦时显示的灰色占位文字
     */
    public static JTextField searchField(String hint) {
        // 匿名子类：在正常绘制之后补画占位文字（Swing 原生 JTextField 没有 placeholder）
        JTextField field = new JTextField() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g); // 先画正常内容和光标
                if (getText().isEmpty() && !isFocusOwner()) {
                    // 空且没焦点才画提示；一聚焦就消失，不影响输入
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON); // 文字抗锯齿
                    g2.setColor(FAINT);
                    g2.setFont(font(Font.PLAIN, 12f));
                    g2.drawString(hint, 12, getHeight() / 2 + 4); // 垂直近似居中（+4 补基线偏移）
                    g2.dispose();
                }
            }
        };
        field.setOpaque(false);
        field.setText("");
        field.setFont(font(Font.PLAIN, 12f));
        field.setForeground(INK);
        field.setCaretColor(ACCENT); // 光标用主题蓝
        // CompoundBorder = 外层圆角描边 + 内层空边距，两层叠出一个有呼吸感的输入框
        field.setBorder(BorderFactory.createCompoundBorder(
            new RoundedBorder(BORDER, 9), new EmptyBorder(7, 12, 7, 12)));
        field.setPreferredSize(new Dimension(0, 34)); // 宽 0 = 交给布局定，高 34
        // ── 焦点监听：聚焦换蓝描边、失焦换回灰描边（只换 border，不动其它属性）──
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                field.setBorder(BorderFactory.createCompoundBorder(
                    new RoundedBorder(ACCENT, 9), new EmptyBorder(7, 12, 7, 12)));
            }

            @Override
            public void focusLost(FocusEvent e) {
                field.setBorder(BorderFactory.createCompoundBorder(
                    new RoundedBorder(BORDER, 9), new EmptyBorder(7, 12, 7, 12)));
            }
        });
        return field;
    }

    /**
     * 输入框/下拉框的统一圆角描边。
     * 调用方：MainFrame 的参数输入框、下拉选择器——传入原组件，化完妆原样返回（可链式使用）。
     */
    public static JComponent field(JComponent component) {
        component.setBorder(BorderFactory.createCompoundBorder(
            new RoundedBorder(BORDER, 8), new EmptyBorder(3, 8, 3, 8)));
        component.setFont(font(Font.PLAIN, 12f));
        return component;
    }

    /**
     * 自定义圆角 Border：Swing 自带边框都是直角的，圆角描边只能自己实现 Border 接口。
     * 三个方法分别回答：怎么画 / 占多少内边距 / 是否不透明。
     */
    private static final class RoundedBorder implements Border {
        private final Color color;  // 描边颜色（聚焦态换 ACCENT 就是换这个值的新实例）
        private final int radius;   // 圆角半径

        RoundedBorder(Color color, int radius) {
            this.color = color;
            this.radius = radius;
        }

        /** 画边框：在组件外沿内缩 0.5px 描一圈圆角矩形（0.5 偏移让 1px 线清晰）。 */
        @Override
        public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            // RoundRectangle2D 的弧宽高 = 半径×2（它要的是「角上椭圆的直径」）
            g2.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f,
                radius * 2f, radius * 2f));
            g2.dispose();
        }

        /** 边框占位：布局和内容绘制会给这四边留出空间（与外层 EmptyBorder 叠加生效）。 */
        @Override
        public Insets getBorderInsets(Component c) {
            return new Insets(6, 10, 6, 10);
        }

        /** false = 边框不承诺填满区域，圆角外的四角可以透出底色。 */
        @Override
        public boolean isBorderOpaque() {
            return false;
        }
    }

    // ------------------------------------------------------------------ 顶栏

    /**
     * 顶部品牌条：深蓝渐变 + 标题/副标题，右侧留给调用方放状态胶囊。
     * 调用方：MainFrame 构造时放在窗口 NORTH；右侧容器用 brandRight() 另建后 add 进来。
     */
    public static JPanel brandBar(String title, String subtitle) {
        // 匿名 JPanel：自绘水平渐变底（左 NAVY → 右深蓝），文字交给子组件
        JPanel bar = new JPanel(new BorderLayout(12, 0)) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                // GradientPaint(起点x,y,起色, 终点x,y,终色)：从左到右的横向渐变
                g2.setPaint(new GradientPaint(0, 0, NAVY, getWidth(), 0, new Color(0x1E3A8A)));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.dispose();
                super.paintComponent(g);
            }
        };
        bar.setOpaque(false);
        bar.setBorder(new EmptyBorder(10, 18, 10, 18)); // 顶栏内边距

        // ── 左侧文字块：大标题在上、小副标题在下 ──
        JPanel text = new JPanel(new BorderLayout(0, 1));
        text.setOpaque(false);
        JLabel titleLabel = new JLabel(title);
        titleLabel.setFont(font(Font.BOLD, 19f));
        titleLabel.setForeground(Color.WHITE);
        JLabel subtitleLabel = new JLabel(subtitle);
        subtitleLabel.setFont(font(Font.PLAIN, 11f));
        subtitleLabel.setForeground(new Color(0xBFD3F5)); // 浅蓝灰副标题，深底上可读又不抢戏
        text.add(titleLabel, BorderLayout.NORTH);
        text.add(subtitleLabel, BorderLayout.CENTER);
        bar.add(text, BorderLayout.WEST);
        return bar;
    }

    /**
     * 顶栏右侧的状态胶囊容器：右对齐 FlowLayout，胶囊之间留 8px。
     * 调用方：MainFrame 往里 add(pill(...)) 后放进 brandBar 的 EAST。
     */
    public static JPanel brandRight() {
        JPanel right = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false); // 透明，露出品牌条渐变底
        return right;
    }
}
