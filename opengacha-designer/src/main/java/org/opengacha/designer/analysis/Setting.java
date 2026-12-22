package org.opengacha.designer.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.config.BannerDef;
import org.opengacha.config.BannerTypeDef;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.CurrencyDef;
import org.opengacha.config.LoadedConfig;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.BannerContext;

/**
 * Where a table is pulled on, and how a pull is paid: reward rules can depend on both.
 *
 * @param banner null for a table no banner uses
 * @param cost what one pull costs; null if it costs nothing
 */
public record Setting(String name, BannerContext context, @Nullable BannerId banner, BannerTypeDef.@Nullable PullCost cost,
        List<Funding> funding) {

    /** Every banner using the table with every way to pay, paid premium currency first. */
    public static List<Setting> of(LoadedConfig config, ConfiguredTable table) {
        List<Setting> settings = new ArrayList<>();
        config.banners().values().stream()
                .filter(banner -> uses(banner, table))
                .sorted(Comparator.comparing(banner -> banner.id().value()))
                .forEach(banner -> {
                    BannerContext context = new BannerContext(banner.id(), config.bannerTags(banner.id()));
                    List<BannerTypeDef.PullCost> costs = config.bannerTypes().get(banner.type()).cost();
                    if (costs.isEmpty()) {
                        settings.add(new Setting(banner.id().value(), context, banner.id(), null, List.of()));
                    }
                    costs.stream().sorted(Comparator.comparing(cost -> kind(config, cost))).forEach(cost -> {
                        CurrencyDef currency = config.currencies().get(cost.currency());
                        for (String source : currency == null ? List.of(cost.currency().value()) : currency.fundingSources()) {
                            settings.add(new Setting(banner.id() + ", paid with " + cost.amount() + " " + source, context, banner.id(), cost,
                                    List.of(Funding.of(source, cost.amount()))));
                        }
                    });
                });
        if (settings.isEmpty()) {
            settings.add(new Setting("no banner uses this table", new BannerContext(new BannerId("none"), Set.of()), null, null, List.of()));
        }
        return settings;
    }

    private static CurrencyDef.Kind kind(LoadedConfig config, BannerTypeDef.PullCost cost) {
        CurrencyDef currency = config.currencies().get(cost.currency());
        return currency == null ? CurrencyDef.Kind.TOKEN : currency.kind();
    }

    private static boolean uses(BannerDef banner, ConfiguredTable table) {
        return banner.rateTable().equals(table.ref())
                || banner.overlays().values().stream().anyMatch(overlay -> table.ref().equals(overlay.rateTable()));
    }
}
