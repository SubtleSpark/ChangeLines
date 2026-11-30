package dev.subtlespark.changelines;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ScrollingUtil;
import com.intellij.vcs.log.CommitId;
import com.intellij.vcs.log.ui.table.GraphTableModel;
import com.intellij.vcs.log.ui.table.VcsLogGraphTable;
import dev.subtlespark.changelines.GitLogStatsColumn.Status;
import git4idea.commands.Git;
import git4idea.commands.GitCommand;
import git4idea.commands.GitLineHandler;
import git4idea.repo.GitRepositoryManager;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

@Service(Service.Level.PROJECT)
public final class GitLogStatsService {
    private static final int BATCH_SIZE = 64;
    private static final Logger LOG = Logger.getInstance(GitLogStatsService.class);
    private final Project project;
    private final Set<View> waiting = new LinkedHashSet<>();
    // 仅 EDT 持有视窗、队列及缓存。每个项目同时最多运行一条 Git 命令。
    private final Map<GraphTableModel, View> views = new LinkedHashMap<>();
    private record Cached(Status status, long loadedAt) {}
    private final Map<CommitId, Cached> cache = new LinkedHashMap<>(128, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<CommitId, Cached> eldest) {
            return size() > 4096;
        }
    };
    static final class Batch {
        final VirtualFile root;
        final EmptyProgressIndicator indicator = new EmptyProgressIndicator();
        private volatile boolean invalidated;

        Batch(VirtualFile root) {
            this.root = root;
        }

        void invalidate() {
            invalidated = true;
            indicator.cancel();
        }

        boolean isCurrent() {
            // indicator.start() 会清除提前到达的取消标记，失效状态需独立保留。
            return !invalidated && !indicator.isCanceled();
        }
    }

    private Batch running;

    public GitLogStatsService(Project project) {
        this.project = project;
    }

    void install(VcsLogGraphTable table, GitLogStatsColumn column) {
        GraphTableModel model = table.getModel();
        if (views.containsKey(model)) return;
        View view = new View(table, column);
        views.put(model, view);
        Disposer.register(table, () -> {
            views.remove(model);
            waiting.remove(view);
            view.timer.stop();
        });
    }

    boolean canRefresh(VcsLogGraphTable table) {
        View view = views.get(table.getModel());
        return view != null && table.isShowing() && table.isColumnVisible(view.column);
    }

    void refresh(VcsLogGraphTable table) {
        if (!canRefresh(table)) return;
        View view = views.get(table.getModel());
        var roots = table.getLogData().getLogProviders().keySet();
        cache.keySet().removeIf(id -> roots.contains(id.getRoot()));
        if (running != null && roots.contains(running.root)) running.invalidate();
        // 连点只重启当前视窗的定时器。取消后的旧批次即使已拿到结果也不能写回。
        waiting.remove(view);
        view.timer.restart();
        table.onColumnDataChanged(view.column);
    }

    private Status cached(CommitId id) {
        Cached entry = cache.get(id);
        if (entry == null) return null;
        if (entry.status == Status.UNAVAILABLE
                && System.nanoTime() - entry.loadedAt >= TimeUnit.SECONDS.toNanos(30)) {
            cache.remove(id);
            return null;
        }
        return entry.status;
    }

    // 从 Graph 的已有索引取得 SHA，无须触发提交详情或文件列表加载。
    private static CommitId commitAt(GraphTableModel model, int row) {
        Integer index = model.getId(row);
        return index == null ? null : model.getLogData().getCommitId(index);
    }

    Status get(GraphTableModel model, int row) {
        CommitId id = commitAt(model, row);
        if (id == null) return Status.UNAVAILABLE;
        Status hit = cached(id);
        if (hit != null) return hit;
        View view = views.get(model);
        if (view != null) view.request(row);
        return Status.LOADING;
    }

    private final class View {
        final VcsLogGraphTable table;
        final GitLogStatsColumn column;
        final Timer timer;
        int lastTop = -1;

        View(VcsLogGraphTable table, GitLogStatsColumn column) {
            this.table = table;
            this.column = column;
            timer = new Timer(200, e -> {
                waiting.add(this);
                dispatch();
            });
            timer.setRepeats(false);
        }

        void request(int row) {
            if (!table.isShowing() || !table.isColumnVisible(column)) return;
            var rows = ScrollingUtil.getVisibleRows(table);
            if (row < rows.first || row > rows.second) return;
            if (rows.first != lastTop || (!timer.isRunning() && !waiting.contains(this))) {
                lastTop = rows.first;
                timer.restart();
            }
        }

        List<CommitId> nextBatch() {
            if (!table.isShowing() || !table.isColumnVisible(column)) return List.of();
            // 合并滚动请求，只在真正派发时读取当前可见行。陈旧的窗口不进入队列。
            var rows = ScrollingUtil.getVisibleRows(table);
            Set<CommitId> missing = new LinkedHashSet<>();
            VirtualFile root = null;
            for (int row = Math.max(0, rows.first); row <= Math.min(rows.second, table.getRowCount() - 1); row++) {
                var id = commitAt(table.getModel(), row);
                if (id == null || cached(id) != null) continue;
                if (root == null) root = id.getRoot();
                if (root.equals(id.getRoot())) missing.add(id);
                if (missing.size() == BATCH_SIZE) break;
            }
            return List.copyOf(missing);
        }
    }

    private void dispatch() {
        if (running != null || project.isDisposed()) return;
        while (!waiting.isEmpty()) {
            View view = waiting.iterator().next();
            waiting.remove(view);
            var batch = view.nextBatch();
            if (batch.isEmpty()) continue;
            var root = batch.getFirst().getRoot();
            var active = new Batch(root);
            running = active;
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                Map<CommitId, Status> result = new HashMap<>();
                try {
                    ProgressManager.getInstance().runProcess(() -> {
                        if (active.isCurrent()) readBatch(root, batch, result);
                    }, active.indicator);
                } catch (ProcessCanceledException ex) {
                    active.invalidate();
                    throw ex;
                } catch (RuntimeException ex) {
                    LOG.debug("Cannot read Git Log line counts", ex);
                } finally {
                    SwingUtilities.invokeLater(() -> finish(active, batch, result));
                }
            });
            return;
        }
    }

    private void readBatch(VirtualFile root, List<CommitId> batch, Map<CommitId, Status> result) {
        var repository = GitRepositoryManager.getInstance(project).getRepositoryForRootQuick(root);
        if (repository == null) return;
        var shallowFile = repository.getRepositoryFiles().getShallowFile().toPath();
        Set<String> boundaries;
        try {
            boundaries = Files.exists(shallowFile) ? Set.copyOf(Files.readAllLines(shallowFile)) : Set.of();
        } catch (IOException ex) {
            LOG.debug("Cannot read shallow Git boundaries", ex);
            return;
        }
        var handler = new GitLineHandler(project, root, GitCommand.SHOW);
        handler.setSilent(true);
        handler.addParameters(GitLogNumstat.OPTIONS);
        List<String> hashes = batch.stream().map(id -> id.getHash().asString())
                .filter(hash -> !boundaries.contains(hash)).toList();
        if (hashes.isEmpty()) return;
        handler.addParameters(hashes);
        handler.endOptions();
        var command = Git.getInstance().runCommand(handler);
        if (!command.success()) return;
        var totals = GitLogNumstat.parse(command.getOutput());
        for (CommitId id : batch) {
            var total = totals.get(id.getHash().asString());
            if (total != null) result.put(id, new Status(total.display()));
        }
    }

    private void finish(Batch active, List<CommitId> batch, Map<CommitId, Status> result) {
        running = null;
        if (project.isDisposed()) return;
        if (active.isCurrent()) {
            long now = System.nanoTime();
            for (CommitId id : batch) {
                cache.put(id, new Cached(result.getOrDefault(id, Status.UNAVAILABLE), now));
            }
        }
        for (View view : List.copyOf(views.values())) {
            if (view.table.isShowing() && view.table.isColumnVisible(view.column)) {
                view.table.onColumnDataChanged(view.column);
            }
        }
        dispatch();
    }
}
