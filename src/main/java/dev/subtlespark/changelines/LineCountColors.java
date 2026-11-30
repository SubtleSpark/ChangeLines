package dev.subtlespark.changelines;

import com.intellij.ui.JBColor;
import java.awt.Color;

final class LineCountColors {
    static final Color ADDED = JBColor.namedColor("ChangeLines.added", new JBColor(0x247A38, 0x73B97B));
    static final Color REMOVED = JBColor.namedColor("ChangeLines.removed", new JBColor(0xC62828, 0xE88989));

    private LineCountColors() {}
}
