#!/usr/bin/env bash
set -euo pipefail

project="fcfs-reservation"
mysql_container="${project}-mysql"
redis_container="${project}-redis"
mysql_database="fcfs_reservation"
mysql_user="reservation"
mysql_password="reservation"
product_option_id=1
allow_redis_drift=0

if [[ $# -gt 0 ]] && ! [[ $# -eq 2 && "$1" == "--confirmed" && "${2:-}" =~ ^(0|[1-9][0-9]*)$ ]]; then
    echo "사용법: $0 [--confirmed 성공건수]" >&2
    exit 1
fi

failures=0

fail() {
    echo "실패: $*" >&2
    failures=$((failures + 1))
}

mysql_query() {
    docker exec "$mysql_container" mysql \
        -N \
        -B \
        -u"$mysql_user" \
        -p"$mysql_password" \
        "$mysql_database" \
        -e "$1"
}

if ! docker ps --format '{{.Names}}' | grep -Fx "$mysql_container" >/dev/null; then
    echo "컨테이너가 실행 중이 아닙니다: $mysql_container" >&2
    exit 1
fi

if ! docker ps --format '{{.Names}}' | grep -Fx "$redis_container" >/dev/null; then
    echo "컨테이너가 실행 중이 아닙니다: $redis_container" >&2
    exit 1
fi

stock_row="$(mysql_query "SELECT total_quantity, remaining_quantity FROM product_stock WHERE product_option_id = ${product_option_id};")"
if [[ -z "$stock_row" ]]; then
    echo "product_option_id=${product_option_id}에 해당하는 product_stock 행이 없습니다" >&2
    exit 1
fi

read -r total_quantity remaining_quantity <<<"$stock_row"

order_row="$(
    mysql_query "
        SELECT
            COALESCE(SUM(status = 'CONFIRMED'), 0),
            COALESCE(SUM(status = 'FAILED'), 0),
            COALESCE(SUM(status = 'PENDING'), 0),
            COUNT(*)
        FROM orders o
        JOIN order_products op ON op.order_id = o.id
        WHERE op.product_option_id = ${product_option_id};
    "
)"
read -r confirmed_orders failed_orders pending_orders total_orders <<<"$order_row"

redis_stock="$(docker exec "$redis_container" redis-cli GET "stock:${product_option_id}" | tr -d '\r')"
expected_remaining=$((total_quantity - confirmed_orders))

echo "product_option_id=${product_option_id}"
echo "total_quantity=${total_quantity}"
echo "confirmed_orders=${confirmed_orders}"
echo "failed_orders=${failed_orders}"
echo "pending_orders=${pending_orders}"
echo "total_orders=${total_orders}"
echo "db_remaining=${remaining_quantity}"
echo "expected_remaining=${expected_remaining}"
echo "redis_stock=${redis_stock:-<missing>}"

if [[ "$confirmed_orders" -gt "$total_quantity" ]]; then
    fail "confirmed_orders(${confirmed_orders})가 total_quantity(${total_quantity})보다 큽니다"
fi

if [[ "$remaining_quantity" -ne "$expected_remaining" ]]; then
    fail "DB remaining(${remaining_quantity})은 total_quantity - confirmed_orders(${expected_remaining})와 같아야 합니다"
fi

if [[ -z "$redis_stock" ]]; then
    fail "Redis stock:${product_option_id} 키가 없습니다"
elif [[ "$redis_stock" != "$remaining_quantity" ]]; then
    if [[ "$allow_redis_drift" == "1" ]]; then
        echo "경고: Redis stock drift 허용 redis=${redis_stock}, db=${remaining_quantity}" >&2
    else
        fail "Redis stock(${redis_stock})은 DB remaining(${remaining_quantity})과 같아야 합니다"
    fi
fi

if [[ "$pending_orders" -ne 0 ]]; then
    fail "완료된 부하테스트 이후 pending_orders는 0이어야 합니다"
fi

if [[ $# -eq 2 ]]; then
    commit_settings="$(mysql_query "
        SELECT @@GLOBAL.innodb_log_writer_threads, @@GLOBAL.innodb_flush_log_at_trx_commit,
               @@GLOBAL.sync_binlog, @@GLOBAL.log_bin;
    ")"
    read -r writer_threads flush_at_commit sync_binlog log_bin <<<"$commit_settings"
    echo "innodb_log_writer_threads=$writer_threads"
    echo "innodb_flush_log_at_trx_commit=$flush_at_commit sync_binlog=$sync_binlog log_bin=$log_bin"
    if [[ "$flush_at_commit" != 1 || "$sync_binlog" != 1 || "$log_bin" != 1 ]]; then
        fail "예약 성공 부하 비교에는 MySQL 커밋 동기화와 바이너리 로그가 모두 활성화되어야 합니다"
    fi

    if [[ "$confirmed_orders" -ne "$2" ]]; then
        fail "응답 성공 수($2)와 확정 주문 수($confirmed_orders)가 다릅니다"
    fi

    invalid_payments="$(mysql_query "
        SELECT COUNT(*) FROM (
            SELECT o.id
            FROM orders o
            JOIN order_products op ON op.order_id = o.id
            LEFT JOIN payments p ON p.order_id = o.id
            WHERE op.product_option_id = ${product_option_id} AND o.status = 'CONFIRMED'
            GROUP BY o.id, o.total_amount
            HAVING COUNT(p.id) <> 1
                OR SUM(p.status = 'APPROVED' AND p.method = 'CREDIT_CARD' AND p.amount = o.total_amount) <> 1
        ) invalid;
    ")"
    echo "invalid_payments=${invalid_payments}"
    if [[ "$invalid_payments" -ne 0 ]]; then
        fail "승인 카드 결제가 한 건이 아니거나 주문 금액과 일치하지 않습니다"
    fi
fi

if [[ "$failures" -gt 0 ]]; then
    exit 1
fi

echo "정합성 검증 통과"
