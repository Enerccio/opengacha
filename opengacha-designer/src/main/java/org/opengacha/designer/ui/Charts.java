package org.opengacha.designer.ui;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.Svg;
import com.vaadin.flow.component.html.Div;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import org.opengacha.common.value.Ppm;

/** Two small charts, drawn as SVG on the server. Each has one series, so its heading names it. */
final class Charts {

    private static final double WIDTH = 720;
    private static final double LEFT = 44;
    private static final double RIGHT = 12;
    private static final double TOP = 26;
    private static final double BOTTOM = 34;

    private Charts() {}

    /** One column of a histogram: pulls {@code from} to {@code to}, and the share of players. */
    record Bin(int from, int to, double share) {}

    /** The chance on each pull since the last hit. */
    static Component pity(List<Ppm> rates) {
        double height = 200;
        StringBuilder svg = open(height, "Chance on each pull since the last hit");
        percentAxis(svg, height, 100);
        double step = (WIDTH - LEFT - RIGHT) / rates.size();
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < rates.size(); i++) {
            line.append(i == 0 ? "M" : "L").append(n(LEFT + step * (i + 0.5))).append(' ').append(n(y(height, rates.get(i).value() / 10_000.0, 100)));
        }
        double bottom = height - BOTTOM;
        svg.append("<path class='og-area' d='").append(line).append('L').append(n(LEFT + step * (rates.size() - 0.5))).append(' ')
                .append(n(bottom)).append('L').append(n(LEFT + step / 2)).append(' ').append(n(bottom)).append("Z'/>");
        svg.append("<path class='og-curve' d='").append(line).append("'/>");
        int every = every(rates.size());
        for (int pull = 1; pull <= rates.size(); pull++) {
            if (pull == 1 || pull % every == 0) {
                text(svg, LEFT + step * (pull - 0.5), height - 16, "middle", "", String.valueOf(pull));
            }
        }
        text(svg, WIDTH - RIGHT, height - 2, "end", "", "pulls since the last hit");
        for (int i = 0; i < rates.size(); i++) {
            double x = LEFT + step * (i + 0.5);
            double y = y(height, rates.get(i).value() / 10_000.0, 100);
            hit(svg, LEFT + step * i, step, height, x, "Pull " + (i + 1) + ": " + Percent.of(rates.get(i).value()) + " %",
                    "<circle cx='" + n(x) + "' cy='" + n(y) + "' r='5'/>");
        }
        return close(svg);
    }

    static List<Bin> bins(int[] pullsToGoal, int count) {
        int[] reached = Arrays.stream(pullsToGoal).filter(pulls -> pulls > 0).toArray();
        int max = Arrays.stream(reached).max().orElse(0);
        if (max == 0) {
            return List.of();
        }
        int width = Math.max(1, (int) Math.ceil((double) max / count));
        // widths people count in: 1, 2, 5, 10, 20, 50, …
        for (int unit = 1; unit <= 100_000_000; unit *= 10) {
            for (int step : new int[] {1, 2, 5}) {
                if (unit * step >= width) {
                    return bins(pullsToGoal.length, reached, max, unit * step);
                }
            }
        }
        return List.of();
    }

    private static List<Bin> bins(int players, int[] reached, int max, int width) {
        int[] counts = new int[(max + width - 1) / width];
        for (int pulls : reached) {
            counts[(pulls - 1) / width]++;
        }
        List<Bin> bins = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) {
            bins.add(new Bin(i * width + 1, (i + 1) * width, (double) counts[i] / players));
        }
        return bins;
    }

    /** How many players needed how many pulls; the spark as a line across. */
    static Component histogram(List<Bin> bins, OptionalInt spark) {
        double height = 230;
        double top = bins.stream().mapToDouble(Bin::share).max().orElse(1) * 100;
        double max = top;
        for (double nice : new double[] {0.5, 1, 2, 5, 10, 20, 50, 100}) {
            if (nice >= top) {
                max = nice;
                break;
            }
        }
        StringBuilder svg = open(height, "Share of players by pulls needed");
        percentAxis(svg, height, max);
        double slot = (WIDTH - LEFT - RIGHT) / bins.size();
        double thick = Math.min(24, slot - 2);
        int every = every(bins.size());
        boolean labelled = false;
        for (int i = 0; i < bins.size(); i++) {
            Bin bin = bins.get(i);
            double x = LEFT + slot * i + (slot - thick) / 2;
            double y = y(height, bin.share() * 100, max);
            double bottom = height - BOTTOM;
            double round = Math.min(4, Math.min(thick / 2, bottom - y));
            if (bin.share() > 0) {
                svg.append(String.format(Locale.ROOT, "<path class='og-column' d='M%s %sV%sQ%s %s %s %sH%sQ%s %s %s %sV%sZ'/>",
                        n(x), n(bottom), n(y + round), n(x), n(y), n(x + round), n(y), n(x + thick - round), n(x + thick), n(y), n(x + thick),
                        n(y + round), n(bottom)));
            }
            if (!labelled && bin.share() * 100 == top) {
                labelled = true;
                text(svg, x + thick / 2, y - 5, "middle", "og-strong", percent(bin.share()));
            }
            if ((i + 1) % every == 0 || bins.size() <= 12) {
                text(svg, LEFT + slot * (i + 1), height - 16, "middle", "", String.valueOf(bin.to()));
            }
        }
        text(svg, WIDTH - RIGHT, height - 2, "end", "", "pulls needed");
        if (spark.isPresent() && spark.getAsInt() <= bins.getLast().to()) {
            double x = LEFT + (WIDTH - LEFT - RIGHT) * spark.getAsInt() / bins.getLast().to();
            svg.append("<line class='og-reference' x1='").append(n(x)).append("' x2='").append(n(x)).append("' y1='").append(n(TOP - 8))
                    .append("' y2='").append(n(height - BOTTOM)).append("'/>");
            text(svg, x, TOP - 13, x > WIDTH - 60 ? "end" : "middle", "", "spark " + spark.getAsInt());
        }
        for (int i = 0; i < bins.size(); i++) {
            Bin bin = bins.get(i);
            hit(svg, LEFT + slot * i, slot, height, LEFT + slot * (i + 0.5),
                    range(bin) + " pulls: " + percent(bin.share()) + " of players", "");
        }
        return close(svg);
    }

    static String range(Bin bin) {
        return bin.from() == bin.to() ? String.valueOf(bin.from()) : bin.from() + "–" + bin.to();
    }

    static String percent(double share) {
        return String.format(Locale.ROOT, "%.1f %%", share * 100);
    }

    private static int every(int count) {
        for (int step : new int[] {1, 2, 5, 10, 20, 50, 100}) {
            if (count / step <= 12) {
                return step;
            }
        }
        return 200;
    }

    private static StringBuilder open(double height, String name) {
        return new StringBuilder("<svg xmlns='http://www.w3.org/2000/svg' role='img' aria-label='").append(name)
                .append("' viewBox='0 0 ").append(n(WIDTH)).append(' ').append(n(height)).append("'>");
    }

    private static Component close(StringBuilder svg) {
        Div chart = new Div(new Svg(svg.append("</svg>").toString()));
        chart.addClassName("og-chart");
        return chart;
    }

    private static double y(double height, double value, double max) {
        return height - BOTTOM - (height - BOTTOM - TOP) * value / max;
    }

    private static void percentAxis(StringBuilder svg, double height, double max) {
        for (int i = 0; i <= 4; i++) {
            double value = max * i / 4;
            double y = y(height, value, max);
            svg.append("<line class='og-grid' x1='").append(n(LEFT)).append("' x2='").append(n(WIDTH - RIGHT)).append("' y1='").append(n(y))
                    .append("' y2='").append(n(y)).append("'/>");
            text(svg, LEFT - 6, y + 4, "end", "", n(value) + " %");
        }
    }

    /** A strip that shows a line and a label while the pointer is over it. */
    private static void hit(StringBuilder svg, double from, double width, double height, double x, String label, String mark) {
        double box = label.length() * 6.2 + 14;
        double left = Math.max(LEFT, Math.min(WIDTH - RIGHT - box, x - box / 2));
        svg.append("<g class='og-hit'><rect x='").append(n(from)).append("' y='0' width='").append(n(width)).append("' height='")
                .append(n(height)).append("'/><g class='og-tip'><line x1='").append(n(x)).append("' x2='").append(n(x)).append("' y1='20' y2='")
                .append(n(height - BOTTOM)).append("'/>").append(mark).append("<rect rx='4' x='").append(n(left)).append("' y='0' width='")
                .append(n(box)).append("' height='20'/>");
        text(svg, left + box / 2, 14, "middle", "", label);
        svg.append("</g></g>");
    }

    /** @param text made here from numbers, never from the configuration */
    private static void text(StringBuilder svg, double x, double y, String anchor, String style, String text) {
        svg.append("<text x='").append(n(x)).append("' y='").append(n(y)).append("' text-anchor='").append(anchor).append("' class='")
                .append(style).append("'>").append(text).append("</text>");
    }

    private static String n(double value) {
        return java.math.BigDecimal.valueOf(value).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }
}
