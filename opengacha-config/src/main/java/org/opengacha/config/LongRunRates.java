package org.opengacha.config;

/**
 * How a rate table's long-run figures (rates with pity, pulls to the featured item) are computed
 * for its disclosure. YAML: {@code long_run_rates: exact} (the default) or {@code simulated}.
 */
public enum LongRunRates {

    /** Solved exactly from the pity chain. Refused when the chain could exceed the state limit. */
    EXACT,

    /**
     * A fixed-seed Monte Carlo run, disclosed as simulated with its margin of error. For tables whose
     * pity chain is too large to solve; must be chosen explicitly.
     */
    SIMULATED;

    public String yaml() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
