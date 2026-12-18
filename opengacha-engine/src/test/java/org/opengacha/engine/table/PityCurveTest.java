package org.opengacha.engine.table;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.opengacha.common.value.Ppm;

class PityCurveTest {

    private static final Ppm BASE = new Ppm(6_000);

    @Test
    void noneKeepsTheBaseRate() {
        assertThat(new PityCurve.None().rate(BASE, 1_000)).isEqualTo(BASE);
    }

    @Test
    void linearAddsAStepPerPullFromItsStart() {
        PityCurve curve = new PityCurve.Linear(74, new Ppm(60_000));

        assertThat(curve.rate(BASE, 73)).isEqualTo(BASE);
        assertThat(curve.rate(BASE, 74)).isEqualTo(new Ppm(66_000));
        assertThat(curve.rate(BASE, 75)).isEqualTo(new Ppm(126_000));
        assertThat(curve.rate(BASE, 89)).isEqualTo(new Ppm(966_000));
        assertThat(curve.rate(BASE, 90)).isEqualTo(Ppm.ONE);
        assertThat(curve.rate(BASE, Integer.MAX_VALUE)).isEqualTo(Ppm.ONE);
    }

    @Test
    void tableUsesTheLatestEntryAtOrBeforeThePull() {
        PityCurve curve = PityCurve.Table.of(Map.of(10, new Ppm(50_000), 20, new Ppm(500_000)));

        assertThat(curve.rate(BASE, 9)).isEqualTo(BASE);
        assertThat(curve.rate(BASE, 10)).isEqualTo(new Ppm(50_000));
        assertThat(curve.rate(BASE, 19)).isEqualTo(new Ppm(50_000));
        assertThat(curve.rate(BASE, 200)).isEqualTo(new Ppm(500_000));
    }

    @Test
    void rejectsImpossibleCurves() {
        assertThatIllegalArgumentException().isThrownBy(() -> new PityCurve.Linear(0, new Ppm(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new PityCurve.Linear(5, Ppm.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> PityCurve.Table.of(Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> PityCurve.Table.of(Map.of(0, new Ppm(1))));
    }
}
