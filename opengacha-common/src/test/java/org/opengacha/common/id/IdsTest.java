package org.opengacha.common.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IdsTest {

    @ParameterizedTest
    @ValueSource(strings = {"a", "char_aria", "premium_free", "limited_aria_2027_01"})
    void slugIdsAcceptValidSlugs(String value) {
        assertThat(new ItemId(value).value()).isEqualTo(value);
        assertThat(new CurrencyId(value).toString()).isEqualTo(value);
        assertThat(new BannerId(value)).isEqualTo(new BannerId(value));
        assertThat(new CategoryId(value).value()).isEqualTo(value);
        assertThat(new PoolId(value).value()).isEqualTo(value);
        assertThat(new PityPoolId(value).value()).isEqualTo(value);
        assertThat(new RateTableId(value).value()).isEqualTo(value);
        assertThat(new CounterKey(value).toString()).isEqualTo(value);
        assertThat(new Tag(value).value()).isEqualTo(value);
        assertThat(new FundingSource(value).value()).isEqualTo(value);
        assertThat(new RuleSetId(value).value()).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "A", "1abc", "_abc", "has space", "dash-ed", "ünï"})
    void slugIdsRejectInvalidSlugs(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ItemId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new CurrencyId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new BannerId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new CategoryId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new PoolId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new PityPoolId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new RateTableId(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new CounterKey(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new Tag(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new FundingSource(value));
        assertThatIllegalArgumentException().isThrownBy(() -> new RuleSetId(value));
    }

    @Test
    void slugIdsRejectTooLongAndNull() {
        assertThat(new ItemId("a".repeat(64)).value()).hasSize(64);
        assertThatIllegalArgumentException().isThrownBy(() -> new ItemId("a".repeat(65)));
        assertThatIllegalArgumentException().isThrownBy(() -> new ItemId(nullString()));
    }

    @Test
    void regionIdRange() {
        assertThat(new RegionId(1).value()).isEqualTo(1);
        assertThat(new RegionId(RegionId.MAX).value()).isEqualTo(0x7FFF);
        assertThatIllegalArgumentException().isThrownBy(() -> new RegionId(0));
        assertThatIllegalArgumentException().isThrownBy(() -> new RegionId(-1));
        assertThatIllegalArgumentException().isThrownBy(() -> new RegionId(RegionId.MAX + 1));
    }

    @Test
    void playerIdEmbedsRegionAndLocalNumber() {
        PlayerId id = PlayerId.of(new RegionId(3), 42);

        assertThat(id.region()).isEqualTo(new RegionId(3));
        assertThat(id.local()).isEqualTo(42);
        assertThat(id.value()).isEqualTo((3L << 48) | 42);
        assertThat(new PlayerId(id.value())).isEqualTo(id);
    }

    @Test
    void playerIdCoversTheWholeRange() {
        PlayerId max = PlayerId.of(new RegionId(RegionId.MAX), PlayerId.MAX_LOCAL);

        assertThat(max.value()).isEqualTo(Long.MAX_VALUE);
        assertThat(max.region().value()).isEqualTo(RegionId.MAX);
        assertThat(max.local()).isEqualTo(PlayerId.MAX_LOCAL);
    }

    @Test
    void playerIdRejectsInvalidValues() {
        assertThatIllegalArgumentException().isThrownBy(() -> new PlayerId(0));
        assertThatIllegalArgumentException().isThrownBy(() -> new PlayerId(-5));
        assertThatIllegalArgumentException().as("no region").isThrownBy(() -> new PlayerId(42));
        assertThatIllegalArgumentException().as("no local number").isThrownBy(() -> new PlayerId(3L << 48));
        assertThatIllegalArgumentException().isThrownBy(() -> PlayerId.of(new RegionId(1), 0));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> PlayerId.of(new RegionId(1), PlayerId.MAX_LOCAL + 1));
    }

    @Test
    void uuidIdsParseAndPrint() {
        UUID uuid = UUID.fromString("0193a5b0-7c3e-7abc-8def-0123456789ab");

        assertThat(PullId.parse(uuid.toString())).isEqualTo(new PullId(uuid));
        assertThat(new TxnId(uuid).toString()).isEqualTo(uuid.toString());
        assertThatIllegalArgumentException().isThrownBy(() -> PullId.parse("nope"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "pull-2027-01-15:0001", "A.b_c:d-e", "0193a5b0-7c3e-7abc-8def-0123456789ab"})
    void idempotencyKeyAcceptsValidKeys(String value) {
        assertThat(new IdempotencyKey(value).value()).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "has space", "semi;colon", "new\nline", "quote'"})
    void idempotencyKeyRejectsInvalidKeys(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> new IdempotencyKey(value));
    }

    @Test
    void idempotencyKeyLengthLimit() {
        assertThat(new IdempotencyKey("k".repeat(128)).value()).hasSize(128);
        assertThatIllegalArgumentException().isThrownBy(() -> new IdempotencyKey("k".repeat(129)));
    }

    @Test
    void sourceRefValidation() {
        assertThat(new SourceRef("quest-123:player-9").toString()).isEqualTo("quest-123:player-9");
        assertThat(new SourceRef("x".repeat(SourceRef.MAX_LENGTH)).value()).hasSize(200);
        assertThatIllegalArgumentException().isThrownBy(() -> new SourceRef(""));
        assertThatIllegalArgumentException().isThrownBy(() -> new SourceRef("   "));
        assertThatIllegalArgumentException().isThrownBy(() -> new SourceRef("x".repeat(201)));
    }

    @SuppressWarnings("NullAway")
    private static String nullString() {
        return null;
    }
}
