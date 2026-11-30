package dev.subtlespark.changelines;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTableCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.ui.JBUI;
import com.intellij.vcs.log.ui.table.GraphTableModel;
import com.intellij.vcs.log.ui.table.VcsLogCellRenderer;
import com.intellij.vcs.log.ui.table.VcsLogGraphTable;
import com.intellij.vcs.log.ui.table.column.VcsLogCustomColumn;
import java.util.Collection;
import javax.swing.JTable;
import javax.swing.table.TableCellRenderer;

public final class GitLogStatsColumn implements VcsLogCustomColumn<GitLogStatsColumn.Status> {
    record Status(String text) {
        static final Status LOADING = new Status("…");
        static final Status UNAVAILABLE = new Status("—");
        @Override public String toString() { return text; }
    }

    @Override public String getId() { return "ChangeLines.LineStats"; }
    @Override public String getLocalizedName() { return "Line Changes"; }
    @Override public boolean isDynamic() { return true; }
    @Override public boolean isEnabledByDefault() { return true; }

    @Override public boolean isAvailable(Project project, Collection<? extends VirtualFile> roots) {
        var manager = ProjectLevelVcsManager.getInstance(project);
        return roots.stream().anyMatch(root -> {
            var vcs = manager.getVcsFor(root);
            return vcs != null && "Git".equals(vcs.getName());
        });
    }

    @Override public Status getStubValue(GraphTableModel model) { return Status.LOADING; }
    @Override public Status getValue(GraphTableModel model, int row) {
        return model.getLogData().getProject().getService(GitLogStatsService.class).get(model, row);
    }
    @Override public TableCellRenderer createTableCellRenderer(VcsLogGraphTable table) {
        table.getLogData().getProject().getService(GitLogStatsService.class).install(table, this);
        return new Renderer();
    }

    private static final class Renderer extends ColoredTableCellRenderer implements VcsLogCellRenderer {
        @Override protected void customizeCellRenderer(JTable table, Object value, boolean selected,
                                                       boolean focused, int row, int column) {
            if (!(value instanceof Status status) || !(table instanceof VcsLogGraphTable graph)) return;
            var base = graph.applyHighlighters(this, row, column, focused, selected);
            int separator = status.text.indexOf(' ');
            if (selected || separator < 0) {
                append(status.text, base);
                return;
            }
            append(status.text.substring(0, separator), new SimpleTextAttributes(base.getStyle(), FileStatus.ADDED.getColor()));
            append(status.text.substring(separator), new SimpleTextAttributes(base.getStyle(), FileStatus.DELETED.getColor()));
        }

        @Override public PreferredWidth getPreferredWidth() {
            return new PreferredWidth.Fixed(table ->
                    table.getFontMetrics(table.getFont()).stringWidth("+9999 −9999") + JBUI.scale(12));
        }
    }
}
