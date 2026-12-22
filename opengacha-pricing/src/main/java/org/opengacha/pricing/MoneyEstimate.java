package org.opengacha.pricing;

import org.opengacha.common.value.Money;
import org.opengacha.config.JurisdictionPoliciesDef.EstimateMethod;

/** What an in-game price is worth in real money, and what the figure is based on. */
public record MoneyEstimate(Money money, EstimateMethod method, int priceCatalogVersion) {}
