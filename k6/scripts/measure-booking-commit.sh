#!/usr/bin/env bash
set -euo pipefail

# 다른 요청이 없는 로컬 전용 DB에서 Performance Schema 누적값의 차이만 읽는다.
snapshot() {
    docker exec -i fcfs-reservation-mysql sh -c 'mysql -N -B -uroot -p"$MYSQL_ROOT_PASSWORD"' <<'SQL'
        SELECT h.BUCKET_TIMER_HIGH, h.COUNT_BUCKET
        FROM performance_schema.events_statements_histogram_by_digest h
        JOIN performance_schema.events_statements_summary_by_digest s
          ON s.SCHEMA_NAME = h.SCHEMA_NAME AND s.DIGEST = h.DIGEST
        WHERE h.SCHEMA_NAME = 'fcfs_reservation' AND s.DIGEST_TEXT = 'COMMIT'
        ORDER BY h.BUCKET_NUMBER;
SQL
}

before="$(snapshot)"
status=0
k6 run "$@" k6/scenarios/booking-success.js || status=$?
if [[ "$status" != 0 && "$status" != 99 ]]; then exit "$status"; fi
after="$(snapshot)"

# 버킷 경계의 단위는 ps다. 첫 실행에는 COMMIT digest가 없을 수 있다.
printf '%s\n' "$before" "---" "$after" | awk -v status="$status" '
    /^---$/ { measuring = 1; next }
    NF == 0 { next }
    !measuring { baseline[$1] = $2; next }
    {
        count = $2 - baseline[$1]
        if (count < 0) reset = 1
        total += count
        upper[++n] = $1
        cumulative[n] = total
        if ($1 > 10000000000) slow10 += count
        if ($1 > 100000000000) slow100 += count
    }
    END {
        if (reset || !total) {
            print "COMMIT 표본이 없거나 측정 중 통계가 초기화되었습니다." > "/dev/stderr"
            exit (status ? status : 1)
        }
        for (i = 1; i <= n; i++) {
            if (cumulative[i] >= total * 0.99) break
        }
        printf "commits=%d p99_upper_ms=%.2f ge_10ms=%d ge_100ms=%d\n", total, upper[i] / 1e9, slow10, slow100
        exit status
    }
'
