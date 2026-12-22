-- Privileges of the application role. Repeatable: Flyway re-runs it whenever this file changes,
-- so every migration that adds a table must also add its grants here.
--
-- The schema is owned by the role that runs migrations. The application connects as a separate
-- role (placeholder "approle") that cannot change the schema and cannot rewrite history:
--   * append-only tables: SELECT, INSERT
--   * mutable tables:     SELECT, INSERT, UPDATE (DELETE only where listed)
--
-- If the role does not exist (single-role development setup) this file does nothing.

do $$
declare
    app_role text := '${approle}';
begin
    if not exists (select 1 from pg_roles where rolname = app_role) then
        raise notice 'Role % does not exist; skipping grants', app_role;
        return;
    end if;

    execute format('revoke all on all tables in schema %I from %I', current_schema(), app_role);
    execute format('revoke create on schema %I from %I', current_schema(), app_role);
    execute format('grant usage on schema %I to %I', current_schema(), app_role);

    -- append-only
    execute format('grant select, insert on idempotency to %I', app_role);
    execute format('grant select, insert on banner_type to %I', app_role);
    execute format('grant select, insert on banner_region_change to %I', app_role);
    execute format('grant select, insert on banner_rate_binding to %I', app_role);
    execute format('grant select, insert on login_identity to %I', app_role);
    execute format('grant select, insert on account_change to %I', app_role);
    execute format('grant select, insert on currency_scope_end to %I', app_role);
    execute format('grant select, insert on ledger to %I', app_role);
    execute format('grant select, insert on lot_consumption to %I', app_role);
    execute format('grant select, insert on acquisition_rules_version to %I', app_role);
    execute format('grant select, insert on acquisition_rule to %I', app_role);
    execute format('grant select, insert on acquisition_rule_grant to %I', app_role);
    execute format('grant select, insert on grant_source_change to %I', app_role);
    execute format('grant select, insert on acquisition to %I', app_role);
    execute format('grant select, insert on grant_record to %I', app_role);
    execute format('grant select, insert on grant_line to %I', app_role);
    execute format('grant select, insert on pull to %I', app_role);
    execute format('grant select, insert on pull_reward to %I', app_role);
    execute format('grant select, insert on shop_purchase to %I', app_role);
    execute format('grant select, insert on store_products_version to %I', app_role);
    execute format('grant select, insert on store_product to %I', app_role);
    execute format('grant select, insert on store_product_listing to %I', app_role);
    execute format('grant select, insert on store_product_grant to %I', app_role);
    execute format('grant select, insert on store_purchase to %I', app_role);
    execute format('grant select, insert on refund_log to %I', app_role);

    execute format('grant select, insert on mail_claim to %I', app_role);
    execute format('grant select, insert on promo_batch to %I', app_role);
    execute format('grant select, insert on promo_redemption to %I', app_role);

    -- mutable, never deleted
    execute format('grant select, insert, update on campaign to %I', app_role);
    execute format('grant select, insert, update on mail to %I', app_role);
    execute format('grant select, insert, update on promo_code to %I', app_role);
    execute format('grant select, insert, update on promo_counter to %I', app_role);
    execute format('grant select, insert, update on reward_drop to %I', app_role);
    execute format('grant select, insert, update on region to %I', app_role);
    execute format('grant select, insert, update on player to %I', app_role);
    execute format('grant select, insert, update on category to %I', app_role);
    execute format('grant select, insert, update on item to %I', app_role);
    execute format('grant select, insert, update on pity_pool to %I', app_role);
    execute format('grant select, insert, update on banner to %I', app_role);
    execute format('grant select, insert, update on banner_region to %I', app_role);
    execute format('grant select, insert, update on currency to %I', app_role);
    execute format('grant select, insert, update on balance to %I', app_role);
    execute format('grant select, insert, update on currency_lot to %I', app_role);
    execute format('grant select, insert, update on grant_source to %I', app_role);
    execute format('grant select, insert, delete on grant_source_rule to %I', app_role);
    execute format('grant select, insert, update on inventory_item to %I', app_role);
    execute format('grant select, insert, update on banner_type_pricing to %I', app_role);
    execute format('grant select, insert, delete on banner_type_cost to %I', app_role);
    execute format('grant select, insert, update, delete on pity_counter to %I', app_role);
    execute format('grant select, insert, update on pity_target to %I', app_role);
    execute format('grant select, insert, update on shop_limit to %I', app_role);
    execute format('grant select, insert, update on debt to %I', app_role);
    execute format('grant select, insert, update on refund_incident to %I', app_role);
    execute format('grant select, insert, update on refund_event to %I', app_role);

    execute format('grant select, insert, update on event_sink to %I', app_role);
    execute format('grant select, insert, update on grant_proposal to %I', app_role);
    execute format('grant select, insert, update on rate_change to %I', app_role);
    execute format('grant select, insert, update on staff_user to %I', app_role);
    execute format('grant select, insert, update on staff_change to %I', app_role);

    -- delivered events can be deleted; a trigger keeps audit events
    execute format('grant select, insert, update, delete on event to %I', app_role);
    execute format('grant usage on sequence event_position_seq to %I', app_role);

    -- drafts can be deleted; triggers refuse everything else
    execute format('grant select, insert, update, delete on rate_table_version to %I', app_role);
    execute format('grant select, insert, update, delete on banner_overlay to %I', app_role);
    execute format('grant select, insert, update, delete on shop_version to %I', app_role);
    execute format('grant select, insert, update, delete on shop_offer to %I', app_role);
    execute format('grant select, insert, update, delete on catalog_document to %I', app_role);
end
$$;
