package com.marketai.quant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class StatsTest {

    @Test
    @DisplayName("Inverse normal matches standard quantiles")
    void normInv() {
        assertThat(Stats.normInv(0.5)).isCloseTo(0, within(1e-9));
        assertThat(Stats.normInv(0.975)).isCloseTo(1.959963985, within(1e-8));
        assertThat(Stats.normInv(0.25)).isCloseTo(-0.6744897502, within(1e-8));
        assertThat(Stats.normInv(0.10)).isCloseTo(-1.2815515655, within(1e-8));
    }

    @Test
    void wilsonBrackets() {
        double[] ci = Stats.wilson(0.6, 100, 1.96);
        assertThat(ci[0]).isLessThan(0.6);
        assertThat(ci[1]).isGreaterThan(0.6);
    }
}
