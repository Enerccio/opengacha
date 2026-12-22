#!/usr/bin/env bash
# From an empty server to the first ten-pull, over the API. Needs curl and jq.
set -euo pipefail
cd "$(dirname "$0")"
URL="${OPENGACHA_URL:-http://localhost:8080}"

call() { # method path token [json]
    local answer status
    answer=$(curl -sS -X "$1" "$URL$2" -H "Content-Type: application/json" ${3:+-H "Authorization: Bearer $3"} \
        -w '\n%{http_code}' ${4:+--data-binary "$4"})
    status=${answer##*$'\n'}
    if [ "$status" -ge 400 ]; then
        echo "$1 $2 failed: $answer" >&2
        exit 1
    fi
    echo "${answer%$'\n'*}"
}
alice() { call "$1" "$2" starter-alice-token "${3:-}"; }
bob() { call "$1" "$2" starter-bob-token "${3:-}"; }

echo "Alice imports the game"
alice POST /admin/catalog/import "$(jq -n --rawfile game game.yaml '{files: [{name: "game.yaml", content: $game}]}')" >/dev/null

publish() { # path body
    bob POST "$1/approve" "$2" >/dev/null
    bob POST "$1/publish" "$2" >/dev/null
}
if [ "$(alice GET /admin/catalog/banner | jq -r '.versions[] | select(.id == "dawn") | .state')" = draft ]; then
    echo "Bob approves and publishes it (nobody can approve their own import)"
    publish /admin/catalog/rate_table '{"id": "limited", "version": 1}'
    publish /admin/catalog/banner '{"id": "dawn"}'
    publish /admin/catalog/shop '{"id": "exchange", "version": 1}'
    publish /admin/campaigns/mail/welcome '{}'
fi

echo "A player registers, claims the welcome mail and pulls ten times"
TOKEN=$(call POST /accounts "" "{\"provider\": \"dev\", \"credential\": \"player-$RANDOM$RANDOM\", \"region\": \"europe\"}" | jq -r .token)
call POST /me/mail/welcome/claim "$TOKEN" >/dev/null
call POST /gacha/pull "$TOKEN" "{\"banner_id\": \"dawn\", \"count\": 10, \"idempotency_key\": \"first-$RANDOM\"}" \
    | jq -r '.pulls[] | "  \(.rarity)★ \(.item)"'
echo "And has now:"
call GET /me/wallet "$TOKEN" | jq -c '.balances[] | {currency, amount}'
