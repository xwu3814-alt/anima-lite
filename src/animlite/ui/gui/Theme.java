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
 * 界面主题：统一配色、字体、圆角卡片、扁平按钮和表格样式。
 *
 * <p>注意：这里只做「视觉层」，不碰任何业务逻辑；组件仍是标准 Swing 组件，
 * 因此可用性、事件和测试都不受影响。</p>
 */
public final class Theme {

    public static final Color BG = new Color(0xF2F5F9);
    public static final Color CARD = Color.WHITE;
    public static final Color NAVY = new Color(0x0F172A);
    public static final Color NAVY_SOFT = new Color(0x1E293B);
    public static final Color INK = new Color(0x1E293B);
    public static final Color MUTED = new Color(0x64748B);
    public static final Color FAINT = new Color(0x94A3B8);
    public static final Color ACCENT = new Color(0x2563EB);
    public static final Color ACCENT_HOVER = new Color(0x3B82F6);
    public static final Color ACCENT_DARK = new Color(0x1D4ED8);
    public static final Color ACCENT_SOFT = new Color(0xE8F0FE);
    public static final Color BORDER = new Color(0xE2E8F0);
    public static final Color BORDER_SOFT = new Color(0xEEF2F7);
    public static final Color ROW_ALT = new Color(0xF8FAFC);
    public static final Color SUCCESS = new Color(0x059669);
    public static final Color SUCCESS_SOFT = new Color(0xD1FAE5);
    public static final Color WARN = new Color(0xB45309);
    public static final Color WARN_SOFT = new Color(0xFEF3C7);

    private static final String FAMILY = pickFamily();
    private static boolean installed;

    private Theme() {
    }

    // ------------------------------------------------------------------ 字体

    private static String pickFamily() {
        java.util.List<String> names = Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment()
            .getAvailableFontFamilyNames());
        for (String candidate : new String[] {"Microsoft YaHei UI", "Microsoft YaHei", "微软雅黑"}) {
            if (names.contains(candidate)) {
                return candidate;
            }
        }
        return Font.SANS_SERIF;
    }

    public static Font font(int style, float size) {
        return new Font(FAMILY, style, 12).deriveFont(style, size);
    }

    // ------------------------------------------------------------------ 全局

    /** 安装全局外观：Nimbus + 蓝色调；重复调用无副作用。 */
    public static void install() {
        if (installed) {
            return;
        }
        installed = true;
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // 保持默认外观，下面的自定义组件仍然生效
        }
        UIManager.put("control", BG);
        UIManager.put("info", Color.WHITE);
        UIManager.put("text", INK);
        UIManager.put("Table.showGrid", Boolean.FALSE);
        UIManager.put("Table.intercellSpacing", new Dimension(0, 0));
        UIManager.put("Table.selectionBackground", ACCENT_SOFT);
        UIManager.put("Table.selectionForeground", INK);
        UIManager.put("TableHeader.background", ROW_ALT);
        UIManager.put("TableHeader.foreground", MUTED);
        UIManager.put("MenuBar.background", CARD);
        UIManager.put("MenuBar.foreground", INK);
        UIManager.put("Menu.foreground", INK);
        UIManager.put("Menu.selectionBackground", ACCENT_SOFT);
        UIManager.put("MenuItem.foreground", INK);
        UIManager.put("MenuItem.selectionBackground", ACCENT_SOFT);
        UIManager.put("PopupMenu.background", CARD);
        UIManager.put("TabbedPane.selected", CARD);
        UIManager.put("TabbedPane.background", BG);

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
        UIManager.put("ToolTip.font", font(Font.PLAIN, 12f));
        UIManager.put("TableHeader.font", font(Font.BOLD, 12f));
    }

    // ------------------------------------------------------------------ 基础组件

    /** 小标题（全大写感的中文 label，代替 TitledBorder）。 */
    public static JLabel sectionTitle(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.BOLD, 12.5f));
        label.setForeground(new Color(0x334155));
        return label;
    }

    public static JLabel muted(String text) {
        JLabel label = new JLabel(text);
        label.setFont(font(Font.PLAIN, 11.5f));
        label.setForeground(MUTED);
        return label;
    }

    /** 圆角描边标签（做状态/来源的小胶囊）。 */
    public static JLabel pill(String text, Color background, Color foreground) {
        JLabel label = new JLabel(text, SwingConstants.CENTER) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(background);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(),
                    getHeight(), getHeight()));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        label.setFont(font(Font.BOLD, 11f));
        label.setForeground(foreground);
        label.setBorder(new EmptyBorder(3, 10, 3, 10));
        label.setOpaque(false);
        return label;
    }

    // ------------------------------------------------------------------ 按钮

    public enum Kind { PRIMARY, SECONDARY, GHOST }

    /** 扁平圆角按钮：主操作蓝底白字，次操作白底描边。 */
    public static JButton button(String text, Kind kind) {
        return new FlatButton(text, kind);
    }

    private static final class FlatButton extends JButton {
        private static final long serialVersionUID = 1L;
        private final Kind kind;
        private boolean hover;
        private boolean press;

        FlatButton(String text, Kind kind) {
            super(text);
            this.kind = kind;
            setFont(font(Font.BOLD, 12f));
            setForeground(kind == Kind.PRIMARY ? Color.WHITE : (kind == Kind.GHOST ? ACCENT : INK));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(new EmptyBorder(8, 16, 8, 16));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    press = false;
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

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill;
            if (kind == Kind.PRIMARY) {
                fill = !isEnabled() ? new Color(0xB9C7E4)
                    : press ? ACCENT_DARK : hover ? ACCENT_HOVER : ACCENT;
            } else if (kind == Kind.GHOST) {
                fill = press ? ACCENT_SOFT : hover ? new Color(0xF1F5FF) : BG;
            } else {
                fill = !isEnabled() ? new Color(0xF1F5F9)
                    : press ? new Color(0xE2E8F0) : hover ? new Color(0xF8FAFC) : Color.WHITE;
            }
            g2.setColor(fill);
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 10, 10));
            if (kind == Kind.SECONDARY) {
                g2.setColor(isEnabled() ? BORDER : BORDER_SOFT);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 10, 10));
            }
            g2.dispose();
            if (!isEnabled() && kind == Kind.PRIMARY) {
                setForeground(new Color(0xF1F5F9));
            }
            super.paintComponent(g);
        }
    }

    // ------------------------------------------------------------------ 卡片

    /** 圆角白卡片：浅描边 + 可选的标题行。 */
    public static JPanel card(String title, JComponent content) {
        JPanel card = new JPanel(new BorderLayout(0, 8)) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(CARD);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth() - 1, getHeight() - 1, 14, 14));
                g2.setColor(BORDER);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 2, getHeight() - 2, 14, 14));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        card.setOpaque(false);
        card.setBorder(new EmptyBorder(6, 12, 6, 12));
        // 放进纵向滚动列时，宽度跟随列宽
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        if (title != null && !title.isBlank()) {
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.add(sectionTitle(title), BorderLayout.WEST);
            card.add(head, BorderLayout.NORTH);
        }
        if (content != null) {
            card.add(content, BorderLayout.CENTER);
        }
        return card;
    }

    // ------------------------------------------------------------------ 滚动/表格

    public static JScrollPane scroll(JComponent view) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(Color.WHITE);
        scroll.setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.getHorizontalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    /** 纵向内容列：宽度跟随视口，高度按内容，放进 JScrollPane 用。 */
    public static JPanel column() {
        return new ScrollColumn();
    }

    private static final class ScrollColumn extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        ScrollColumn() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 18;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return visibleRect.height;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    /** 表格统一样式：无网格、斑马行、加高行距、浅色表头。 */
    public static void table(JTable table) {
        table.setRowHeight(30);
        table.setShowGrid(false);
        table.setShowHorizontalLines(false);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.setFont(font(Font.PLAIN, 12f));
        table.setForeground(INK);
        table.setBackground(Color.WHITE);
        table.setSelectionBackground(ACCENT_SOFT);
        table.setSelectionForeground(INK);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        table.setBorder(BorderFactory.createEmptyBorder());
        JTableHeader header = table.getTableHeader();
        header.setDefaultRenderer(new HeaderRenderer());
        header.setPreferredSize(new Dimension(0, 34));
        header.setReorderingAllowed(false);
        header.setBorder(new MatteBorder(0, 0, 1, 0, BORDER));
        header.setBackground(ROW_ALT);
        table.setDefaultRenderer(Object.class, new ZebraRenderer());
    }

    private static final class HeaderRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        HeaderRenderer() {
            setOpaque(true);
            setHorizontalAlignment(SwingConstants.LEFT);
            setBorder(new EmptyBorder(0, 8, 0, 8));
        }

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

    private static final class ZebraRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        ZebraRenderer() {
            setOpaque(true);
            setBorder(new EmptyBorder(0, 8, 0, 8));
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                       boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            setBorder(new EmptyBorder(0, 8, 0, 8));
            int modelColumn = table.convertColumnIndexToModel(column);
            String text = value == null ? "" : value.toString();
            if (selected) {
                setBackground(ACCENT_SOFT);
                setForeground(INK);
            } else {
                setBackground(row % 2 == 0 ? Color.WHITE : ROW_ALT);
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

    /** 搜索框：圆角描边 + 占位提示。 */
    public static JTextField searchField(String hint) {
        JTextField field = new JTextField() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                if (getText().isEmpty() && !isFocusOwner()) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    g2.setColor(FAINT);
                    g2.setFont(font(Font.PLAIN, 12f));
                    g2.drawString(hint, 12, getHeight() / 2 + 4);
                    g2.dispose();
                }
            }
        };
        field.setOpaque(false);
        field.setText("");
        field.setFont(font(Font.PLAIN, 12f));
        field.setForeground(INK);
        field.setCaretColor(ACCENT);
        field.setBorder(BorderFactory.createCompoundBorder(
            new RoundedBorder(BORDER, 9), new EmptyBorder(7, 12, 7, 12)));
        field.setPreferredSize(new Dimension(0, 34));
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

    /** 输入框/下拉框的统一圆角描边。 */
    public static JComponent field(JComponent component) {
        component.setBorder(BorderFactory.createCompoundBorder(
            new RoundedBorder(BORDER, 8), new EmptyBorder(3, 8, 3, 8)));
        component.setFont(font(Font.PLAIN, 12f));
        return component;
    }

    private static final class RoundedBorder implements Border {
        private final Color color;
        private final int radius;

        RoundedBorder(Color color, int radius) {
            this.color = color;
            this.radius = radius;
        }

        @Override
        public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f,
                radius * 2f, radius * 2f));
            g2.dispose();
        }

        @Override
        public Insets getBorderInsets(Component c) {
            return new Insets(6, 10, 6, 10);
        }

        @Override
        public boolean isBorderOpaque() {
            return false;
        }
    }

    // ------------------------------------------------------------------ 顶栏

    /** 顶部品牌条：深蓝渐变 + 标题/副标题，右侧留给调用方放状态胶囊。 */
    public static JPanel brandBar(String title, String subtitle) {
        JPanel bar = new JPanel(new BorderLayout(12, 0)) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setPaint(new GradientPaint(0, 0, NAVY, getWidth(), 0, new Color(0x1E3A8A)));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.dispose();
                super.paintComponent(g);
            }
        };
        bar.setOpaque(false);
        bar.setBorder(new EmptyBorder(10, 18, 10, 18));

        JPanel text = new JPanel(new BorderLayout(0, 1));
        text.setOpaque(false);
        JLabel titleLabel = new JLabel(title);
        titleLabel.setFont(font(Font.BOLD, 19f));
        titleLabel.setForeground(Color.WHITE);
        JLabel subtitleLabel = new JLabel(subtitle);
        subtitleLabel.setFont(font(Font.PLAIN, 11f));
        subtitleLabel.setForeground(new Color(0xBFD3F5));
        text.add(titleLabel, BorderLayout.NORTH);
        text.add(subtitleLabel, BorderLayout.CENTER);
        bar.add(text, BorderLayout.WEST);
        return bar;
    }

    /** 顶栏右侧的状态胶囊容器。 */
    public static JPanel brandRight() {
        JPanel right = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        return right;
    }
}
