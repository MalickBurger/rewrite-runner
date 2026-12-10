package io.github.skhokhlov.rewriterunner.plugin;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses OpenRewrite's unified git patch output into one diff string per changed file.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class PatchParser {
    private static final Pattern DIFF_HEADER = Pattern.compile("(?m)^diff --git ");
    private static final Pattern OLD_PATH_HEADER = Pattern.compile("(?m)^---\\s+(.+)$");
    private static final Pattern NEW_PATH_HEADER = Pattern.compile("(?m)^\\+\\+\\+\\s+(.+)$");

    private PatchParser() {}

    public static Map<Path, String> parse(String content) {
        if (content.isBlank()) {
            return Map.of();
        }

        List<Integer> starts = new ArrayList<>();
        Matcher matcher = DIFF_HEADER.matcher(content);
        while (matcher.find()) {
            starts.add(matcher.start());
        }
        if (starts.isEmpty()) {
            return Map.of();
        }

        Map<Path, String> diffs = new LinkedHashMap<>();
        for (int index = 0; index < starts.size(); index++) {
            int start = starts.get(index);
            int end = index + 1 < starts.size() ? starts.get(index + 1) : content.length();
            String diff = content.substring(start, end).stripTrailing();
            Path path = extractPath(diff);
            if (path == null) {
                continue;
            }
            diffs.put(path, diff + "\n");
        }
        return diffs;
    }

    private static @Nullable Path extractPath(String diff) {
        Matcher oldMatch = OLD_PATH_HEADER.matcher(diff);
        String oldPath = oldMatch.find() ? normalizeDiffPath(oldMatch.group(1)) : null;
        Matcher newMatch = NEW_PATH_HEADER.matcher(diff);
        String newPath = newMatch.find() ? normalizeDiffPath(newMatch.group(1)) : null;
        String chosen = newPath != null ? newPath : oldPath;
        return chosen != null ? Path.of(chosen) : null;
    }

    private static @Nullable String normalizeDiffPath(String receiver) {
        int tab = receiver.indexOf('\t');
        String path = (tab < 0 ? receiver : receiver.substring(0, tab)).strip();
        if (path.equals("/dev/null")) {
            return null;
        }
        String withoutA = path.startsWith("a/") ? path.substring("a/".length()) : path;
        return withoutA.startsWith("b/") ? withoutA.substring("b/".length()) : withoutA;
    }
}
