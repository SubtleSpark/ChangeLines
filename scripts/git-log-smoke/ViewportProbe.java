package smoke;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.StartupActivity;
import com.intellij.ide.ui.LafManager;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.intellij.vcs.log.ui.VcsLogUiImpl;
import com.intellij.vcs.log.ui.table.VcsLogGraphTable;
import com.intellij.vcs.log.ui.table.column.VcsLogColumnUtilKt;
import com.intellij.vcs.log.ui.table.column.VcsLogCustomColumn;
import git4idea.config.GitVcsApplicationSettings;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import kotlin.Unit;

/** Runs only in the disposable sandbox created by run.py. */
public final class ViewportProbe implements StartupActivity.DumbAware {
    private int phase;
    private Path gitDir;

    @Override public void runActivity(Project project) {
        gitDir = Path.of(project.getBasePath(), ".git");
        GitVcsApplicationSettings.getInstance().setPathToGit(System.getProperty("changelines.smoke.git"));
        var start = new Timer(1000, null);
        start.addActionListener(event -> {
            if (!VcsProjectLog.isAvailable(project)) return;
            start.stop();
            String theme = System.getProperty("changelines.smoke.theme");
            if (theme != null) {
                var laf = LafManager.getInstance();
                laf.setCurrentUIThemeLookAndFeel(theme.equals("light") ? laf.getDefaultLightLaf() : laf.getDefaultDarkLaf());
                laf.updateUI();
                if (JBColor.isBright() != theme.equals("light")) throw new AssertionError("theme " + theme);
            }
            VcsProjectLog.runInMainLog(project, ui -> {
                var table = ((VcsLogUiImpl)ui).getTable();
                var column = VcsLogCustomColumn.KEY.getExtensionList().stream()
                        .filter(c -> c.getId().equals("ChangeLines.LineStats")).findFirst().orElseThrow();
                var timer = new Timer(3000, null);
                timer.addActionListener(e -> {
                    if (!table.isShowing() || table.getRowCount() < 901) return;
                    try {
                        sample(table, column);
                        if (++phase == 10) { timer.stop(); log("DONE"); }
                    } catch (Throwable error) {
                        timer.stop();
                        log("FAIL " + error);
                    }
                });
                timer.start();
                return Unit.INSTANCE;
            });
        });
        start.setInitialDelay(10000);
        start.start();
    }

    private void sample(VcsLogGraphTable table, VcsLogCustomColumn<?> column) throws Exception {
        var rect = table.getVisibleRect();
        int first = table.rowAtPoint(rect.getLocation());
        int last = table.rowAtPoint(new java.awt.Point(rect.x, rect.y + rect.height - 1));
        boolean visible = table.isColumnVisible(column);
        log(System.currentTimeMillis() + " " + phase + " " + first + " " + last + " " + visible);
        var button = findButton(SwingUtilities.getWindowAncestor(table));
        if (button == null || button.isEnabled() != visible) {
            throw new AssertionError("refresh button present=" + (button != null)
                    + " enabled=" + (button != null && button.isEnabled()) + " column=" + visible);
        }
        if (visible != (phase != 7 && phase != 8)) throw new AssertionError("column visibility");
        if (visible) {
            String expected = switch (phase) {
                case 3, 4 -> "—";
                case 5 -> "…";
                default -> "+1 −1";
            };
            for (int row = first; row <= last; row++) {
                var value = column.getValue(table.getModel(), row);
                if (!expected.equals(String.valueOf(value))) throw new AssertionError("row " + row + " = " + value);
            }
        }
        switch (phase) {
            case 0 -> {
                var toolbarIds = java.util.Arrays.stream(button.getParent().getComponents())
                        .filter(c -> c instanceof ActionButton && c.isShowing())
                        .map(c -> ActionManager.getInstance().getId(((ActionButton)c).getAction())).toList();
                int refresh = toolbarIds.indexOf("Vcs.Log.Refresh");
                if (refresh < 0 || toolbarIds.indexOf("ChangeLines.RecalculateLogStats") != refresh + 1) {
                    throw new AssertionError("toolbar order " + toolbarIds);
                }
                checkRenderer(table, column, first);
                var order = table.getVisibleColumns().stream().map(c -> c.getId()).toList();
                int author = order.indexOf("Default.Author");
                VcsLogColumnUtilKt.moveColumn(table.getProperties(), column, author + 1);
                var moved = table.getVisibleColumns().stream().map(c -> c.getId()).toList();
                if (moved.indexOf(column.getId()) != author + 1 || moved.indexOf("Default.Date") != author + 2) {
                    throw new AssertionError("native column order " + moved);
                }
                for (int row = 50; row <= 900; row += 10) table.scrollRectToVisible(table.getCellRect(row, 1, true));
            }
            case 1 -> table.scrollRectToVisible(table.getCellRect(0, 1, true));
            case 2 -> {
                // 同一 SHA 改用二进制属性。只有真正重跑 numstat，显示值才会改变。
                Files.writeString(gitDir.resolve("info/attributes"), "sample binary\n");
                clickBurst(button);
            }
            case 3 -> table.scrollRectToVisible(table.getCellRect(900, 1, true));
            case 4 -> {
                Files.createFile(gitDir.resolve("hold-next"));
                button.click();
            }
            case 5 -> {
                if (!Files.exists(gitDir.resolve("held"))) throw new AssertionError("batch did not reach the gate");
                Files.writeString(gitDir.resolve("info/attributes"), "");
                clickBurst(button);
                Files.createFile(gitDir.resolve("release"));
            }
            case 6 -> {
                button.click();
                VcsLogColumnUtilKt.removeColumn(table.getProperties(), column);
                table.scrollRectToVisible(table.getCellRect(450, 1, true));
                ActionToolbar.findToolbarBy(button).updateActionsImmediately();
            }
            case 7 -> {
                clickBurst(button);
                table.scrollRectToVisible(table.getCellRect(650, 1, true));
            }
            case 8 -> {
                VcsLogColumnUtilKt.addColumn(table.getProperties(), column);
                ActionToolbar.findToolbarBy(button).updateActionsImmediately();
            }
        }
    }

    private static void clickBurst(ActionButton button) {
        for (int click = 0; click < 8; click++) button.click();
    }

    private static ActionButton findButton(Component component) {
        if (component instanceof ActionButton button && button.isShowing()
                && "ChangeLines.RecalculateLogStats".equals(ActionManager.getInstance().getId(button.getAction()))) {
            return button;
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                var button = findButton(child);
                if (button != null) return button;
            }
        }
        return null;
    }

    private static void checkRenderer(VcsLogGraphTable table, VcsLogCustomColumn<?> column, int row) {
        int index = table.getColumnViewIndex(column);
        var renderer = table.getCellRenderer(row, index);
        var value = column.getValue(table.getModel(), row);
        var component = renderer.getTableCellRendererComponent(table, value, false, false, row, index);
        var cell = com.intellij.util.ui.UIUtil.findComponentOfType((javax.swing.JComponent)component, SimpleColoredComponent.class);
        var parts = cell.iterator();
        if (!parts.next().equals("+1") || !new JBColor(0x247A38, 0x73B97B).equals(parts.getTextAttributes().getFgColor())
                || !parts.next().equals(" −1") || !new JBColor(0xC62828, 0xE88989).equals(parts.getTextAttributes().getFgColor())) {
            throw new AssertionError("unselected line-count palette or text");
        }
        int date = table.getVisibleColumns().stream().map(c -> c.getId()).toList().indexOf("Default.Date");
        for (boolean focused : new boolean[]{true, false}) {
            var selected = renderer.getTableCellRendererComponent(table, value, true, focused, row, index);
            var nativeCell = table.getCellRenderer(row, date)
                    .getTableCellRendererComponent(table, "date", true, focused, row, date);
            if (!nativeCell.getForeground().equals(selected.getForeground()) ||
                    !nativeCell.getBackground().equals(selected.getBackground())) throw new AssertionError("selection colors");
        }
    }

    private static void log(String message) {
        try {
            Files.writeString(Path.of(System.getProperty("idea.log.path"), "viewport-probe"),
                    message + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
