package org.opengacha.designer.ui;

import java.util.ArrayList;
import java.util.List;

/** The lines two texts differ in, with a few lines around them. */
final class LineDiff {

    private static final int AROUND = 2;
    private static final long MAX_CELLS = 4_000_000;

    /** @param mark ' ' for a line in both, '-' only before, '+' only after, '…' for lines left out */
    record Line(char mark, String text) {}

    private LineDiff() {}

    static List<Line> of(String before, String after) {
        List<String> a = before.lines().toList();
        List<String> b = after.lines().toList();
        int start = 0;
        while (start < a.size() && start < b.size() && a.get(start).equals(b.get(start))) {
            start++;
        }
        int end = 0;
        while (end < a.size() - start && end < b.size() - start && a.get(a.size() - 1 - end).equals(b.get(b.size() - 1 - end))) {
            end++;
        }
        List<Line> all = new ArrayList<>();
        a.subList(0, start).forEach(line -> all.add(new Line(' ', line)));
        middle(a.subList(start, a.size() - end), b.subList(start, b.size() - end), all);
        a.subList(a.size() - end, a.size()).forEach(line -> all.add(new Line(' ', line)));
        return shorten(all);
    }

    private static void middle(List<String> a, List<String> b, List<Line> out) {
        int i = 0;
        int j = 0;
        if ((long) a.size() * b.size() <= MAX_CELLS) {
            int[][] common = new int[a.size() + 1][b.size() + 1];
            for (int x = a.size() - 1; x >= 0; x--) {
                for (int y = b.size() - 1; y >= 0; y--) {
                    common[x][y] = a.get(x).equals(b.get(y)) ? common[x + 1][y + 1] + 1 : Math.max(common[x + 1][y], common[x][y + 1]);
                }
            }
            while (i < a.size() && j < b.size()) {
                if (a.get(i).equals(b.get(j))) {
                    out.add(new Line(' ', a.get(i++)));
                    j++;
                } else if (common[i + 1][j] >= common[i][j + 1]) {
                    out.add(new Line('-', a.get(i++)));
                } else {
                    out.add(new Line('+', b.get(j++)));
                }
            }
        }
        a.subList(i, a.size()).forEach(line -> out.add(new Line('-', line)));
        b.subList(j, b.size()).forEach(line -> out.add(new Line('+', line)));
    }

    private static List<Line> shorten(List<Line> all) {
        boolean[] keep = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).mark() != ' ') {
                for (int k = Math.max(0, i - AROUND); k <= Math.min(all.size() - 1, i + AROUND); k++) {
                    keep[k] = true;
                }
            }
        }
        List<Line> shown = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (keep[i]) {
                shown.add(all.get(i));
            } else if (i == 0 || keep[i - 1]) {
                shown.add(new Line('…', ""));
            }
        }
        return shown.stream().allMatch(line -> line.mark() == '…') ? List.of() : shown;
    }
}
