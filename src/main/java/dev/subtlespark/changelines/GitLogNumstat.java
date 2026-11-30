package dev.subtlespark.changelines;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class GitLogNumstat {
    static final List<String> OPTIONS = List.of("--no-walk=unsorted", "--format=@%H", "--root",
            "--diff-merges=first-parent", "--find-renames", "--numstat", "--no-ext-diff", "--no-textconv",
            "--ignore-submodules=none", "--no-notes", "--no-show-signature", "--no-color");

    record Total(long added, long deleted, boolean binaryOnly) {
        String display() {
            return binaryOnly ? "—" : "+" + added + " −" + deleted;
        }
    }

    static Map<String, Total> parse(List<String> lines) {
        Map<String, Total> result = new HashMap<>();
        String hash = null;
        long added = 0, deleted = 0;
        boolean binary = false, text = false;
        for (String line : lines) {
            if (line.isEmpty()) continue;
            if (line.startsWith("@")) {
                if (hash != null) result.put(hash, new Total(added, deleted, binary && !text));
                hash = line.substring(1);
                added = deleted = 0;
                binary = text = false;
                continue;
            }
            // 非 -z 模式下 Git 会引用带制表符和换行的路径，只读前两栏。
            String[] fields = line.split("\\t", 3);
            if (hash == null || fields.length != 3) throw new IllegalArgumentException("Malformed numstat");
            if (fields[0].equals("-") && fields[1].equals("-")) {
                binary = true;
            } else {
                added += Long.parseLong(fields[0]);
                deleted += Long.parseLong(fields[1]);
                text = true;
            }
        }
        if (hash != null) result.put(hash, new Total(added, deleted, binary && !text));
        return result;
    }
}
