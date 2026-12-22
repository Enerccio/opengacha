package org.opengacha.rewards;

import static org.jooq.impl.DSL.concat;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.min;
import static org.jooq.impl.DSL.notExists;
import static org.jooq.impl.DSL.selectOne;
import static org.jooq.impl.DSL.sum;
import static org.jooq.impl.DSL.val;
import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.MAIL;
import static org.opengacha.persistence.jooq.Tables.REFUND_INCIDENT;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.TableField;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.config.CampaignDef;
import org.opengacha.persistence.TransactionRunner;

/**
 * Mail the server writes itself: currency about to expire (design §8.1) and a debt's grace period
 * about to end (§12.1). Each notice is sent once, so the jobs can run on every server.
 */
public final class MailNotices {

    private static final Actor SYSTEM = new Actor("system");

    private final TransactionRunner runner;
    private final Clock clock;
    private final Mailbox mailbox;

    public MailNotices(TransactionRunner runner, Clock clock, Mailbox mailbox) {
        this.runner = runner;
        this.clock = clock;
        this.mailbox = mailbox;
    }

    /**
     * Tells players about currency that expires within {@code lead}: one mail per currency and day
     * of expiry (UTC). The text may use <code>{amount}</code>, <code>{currency}</code> and <code>{date}</code>.
     *
     * @return the number of mails sent; less than {@code max} means none are left
     */
    public int currencyExpiring(Duration lead, CampaignDef.Mail text, int max) {
        Instant now = clock.instant();
        Field<String> day = field("to_char({0} at time zone 'UTC', 'YYYY-MM-DD')", String.class, CURRENCY_LOT.EXPIRES_AT);
        Field<String> ref = concat(val("expiry:"), CURRENCY_LOT.CURRENCY_ID, val(":"), day);
        var due = runner.inTransaction(dsl -> dsl
                .select(CURRENCY_LOT.PLAYER_ID, CURRENCY_LOT.CURRENCY_ID, day, sum(CURRENCY_LOT.REMAINING), min(CURRENCY_LOT.EXPIRES_AT))
                .from(CURRENCY_LOT)
                .where(CURRENCY_LOT.REMAINING.gt(0L), CURRENCY_LOT.EXPIRES_AT.gt(Db.at(now)), CURRENCY_LOT.EXPIRES_AT.le(Db.at(now.plus(lead))),
                        notSent(CURRENCY_LOT.PLAYER_ID, ref))
                .groupBy(CURRENCY_LOT.PLAYER_ID, CURRENCY_LOT.CURRENCY_ID, day)
                .orderBy(min(CURRENCY_LOT.EXPIRES_AT))
                .limit(max)
                .fetch());
        for (var row : due) {
            String amount = row.value4().toPlainString();
            send(row.value1(), "expiry:" + row.value2() + ":" + row.value3(), new CampaignDef.Mail(
                    fill(text.title(), amount, row.value2(), row.value3()), fill(text.body(), amount, row.value2(), row.value3())),
                    row.value5().toInstant());
        }
        return due.size();
    }

    /**
     * Tells players their debt's grace period ends soon, once the refund policy's warning time is
     * reached. The text may use <code>{date}</code>.
     *
     * @return the number of mails sent; less than {@code max} means none are left
     */
    public int graceEnding(CampaignDef.Mail text, int max) {
        Field<String> ref = concat(val("grace:"), REFUND_INCIDENT.INCIDENT_ID.cast(String.class));
        var due = runner.inTransaction(dsl -> dsl
                .select(REFUND_INCIDENT.PLAYER_ID, REFUND_INCIDENT.INCIDENT_ID, REFUND_INCIDENT.GRACE_ENDS_AT)
                .from(REFUND_INCIDENT)
                .where(REFUND_INCIDENT.GRACE_STATE.eq("RUNNING"), REFUND_INCIDENT.GRACE_WARNED_AT.isNotNull(),
                        REFUND_INCIDENT.GRACE_ENDS_AT.gt(Db.now(clock)), notSent(REFUND_INCIDENT.PLAYER_ID, ref))
                .orderBy(REFUND_INCIDENT.GRACE_ENDS_AT)
                .limit(max)
                .fetch());
        for (var row : due) {
            String date = row.value3().toLocalDate().toString();
            send(row.value1(), "grace:" + row.value2(), new CampaignDef.Mail(fill(text.title(), "", "", date), fill(text.body(), "", "", date)),
                    row.value3().toInstant());
        }
        return due.size();
    }

    private static Condition notSent(TableField<?, Long> player, Field<String> ref) {
        return notExists(selectOne().from(MAIL)
                .where(MAIL.PLAYER_ID.eq(player), MAIL.SOURCE_ID.eq(Mailbox.NOTICE), MAIL.SOURCE_REF.eq(ref)));
    }

    private void send(long player, String ref, CampaignDef.Mail text, Instant expiresAt) {
        runner.inPlayerTransaction(new PlayerId(player), tx -> expiresAt.isAfter(clock.instant())
                ? mailbox.send(tx, new MailRequest(new GrantRequest(Mailbox.NOTICE, new SourceRef(ref), List.of(), SYSTEM, null, null, null),
                        text.title(), text.body(), expiresAt))
                : null);
    }

    private static String fill(String text, String amount, String currency, String date) {
        return text.replace("{amount}", amount).replace("{currency}", currency).replace("{date}", date);
    }
}
