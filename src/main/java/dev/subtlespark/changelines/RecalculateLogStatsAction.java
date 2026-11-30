package dev.subtlespark.changelines;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.vcs.log.VcsLogDataKeys;
import com.intellij.vcs.log.ui.MainVcsLogUi;
import org.jetbrains.annotations.NotNull;

public final class RecalculateLogStatsAction extends DumbAwareAction {
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.EDT;
    }

    @Override public void update(@NotNull AnActionEvent event) {
        var service = service(event);
        var ui = event.getData(VcsLogDataKeys.VCS_LOG_UI);
        if (!(ui instanceof MainVcsLogUi log) || log.getTable().getLogData().getLogProviders().values().stream()
                .noneMatch(provider -> "Git".equals(provider.getSupportedVcs().getName()))) {
            event.getPresentation().setEnabledAndVisible(false);
            return;
        }
        var presentation = event.getPresentation();
        boolean enabled = service != null && service.canRefresh(log.getTable());
        presentation.setEnabled(enabled);
        presentation.setVisible(true);
        presentation.setDescription(enabled ? getTemplatePresentation().getDescription()
                : "显示 Line Changes 列后可重新计算增删行数");
    }

    @Override public void actionPerformed(@NotNull AnActionEvent event) {
        var service = service(event);
        if (service != null && event.getData(VcsLogDataKeys.VCS_LOG_UI) instanceof MainVcsLogUi log) {
            service.refresh(log.getTable());
        }
    }

    private static GitLogStatsService service(AnActionEvent event) {
        var project = event.getProject();
        return project == null ? null : project.getServiceIfCreated(GitLogStatsService.class);
    }
}
