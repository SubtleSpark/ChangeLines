package dev.subtlespark.changelines;

import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.LightVirtualFile;

public final class GitLogStatsRefreshTest extends LightPlatformTestCase {
    public void testInvalidationSurvivesLateWorkerStart() {
        var batch = new GitLogStatsService.Batch(new LightVirtualFile("repo"));
        assertTrue(batch.isCurrent());
        batch.invalidate();
        batch.indicator.start();
        try {
            assertFalse(batch.isCurrent());
        } finally {
            batch.indicator.stop();
        }
    }
}
