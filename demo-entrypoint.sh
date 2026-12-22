#!/bin/bash
# DEMO_SCENARIO: normal | high-pps | packet-loss | latency | overload | upload | lag | loss | lag_loss
SERVER_HOST="${SERVER_HOST:-host.docker.internal}"
SCENARIO="${DEMO_SCENARIO:-normal}"
TRAFFIC_TARGET="${DEMO_TRAFFIC_TARGET:-$SERVER_HOST}"
DELAY_MS="${DEMO_DELAY_MS:-200}"
LOSS_PCT="${DEMO_LOSS_PCT:-8}"

# Lưu lượng lớn (overload/upload) gửi tới gateway của mạng Docker, KHÔNG gửi tới máy host:
# trên Docker Desktop, đường container -> host đi qua lớp chuyển tiếp phần mềm, bị nghẽn sẽ làm
# ping của MỌI container khác tăng vọt và mất gói (các Agent bình thường cũng bị báo Critical).
docker_gateway() {
  ip route 2>/dev/null | awk '/^default/ {print $3; exit}'
}
BULK_TARGET="${DEMO_BULK_TARGET:-$(docker_gateway)}"
BULK_TARGET="${BULK_TARGET:-$TRAFFIC_TARGET}"

echo "[demo] scenario=$SCENARIO target=$TRAFFIC_TARGET bulk=$BULK_TARGET server=$SERVER_HOST"

apply_netem() {
  if ! tc qdisc replace dev eth0 root netem "$@" 2>/dev/null; then
    echo "[demo] WARNING: khong bat duoc tc netem (thieu NET_ADMIN hoac kernel khong ho tro)" >&2
  else
    echo "[demo] netem: $*"
  fi
}

apply_required_netem() {
  if ! tc qdisc replace dev eth0 root netem "$@"; then
    echo "[demo] ERROR: khong the ap dung netem cho scenario $SCENARIO" >&2
    exit 1
  fi
}

normal_traffic() {
  while true; do
    ping -c 5 -i 0.2 -s $((200 + RANDOM % 1000)) "$TRAFFIC_TARGET" >/dev/null 2>&1
    curl -s -o /dev/null "http://$TRAFFIC_TARGET:8080/" 2>/dev/null
    sleep $((1 + RANDOM % 3))
  done
}

# Ping gói 60 KB liên tục tới gateway Docker: mỗi gói đi và về nên RX ≈ TX ≈ 60 KB / interval
# (thực tế thấp hơn lý thuyết một chút). Interval càng nhỏ thì băng thông càng lớn.
flood() {
  local interval="$1"
  echo "[demo] flood ping interval=${interval}s size=60000 -> $BULK_TARGET"
  # Ping chạy liên tục (không -c) để băng thông đều, không có khoảng nghỉ kéo trung bình xuống.
  # Vòng lặp chỉ để chạy lại nếu ping bị thoát.
  while true; do
    ping -i "$interval" -s 60000 -q "$BULK_TARGET" >/dev/null 2>&1
    sleep 1
  done
}

case "$SCENARIO" in
  high-pps)
    echo "[demo] METRICS pps override is configured in the agent environment"
    ;;
  packet-loss)
    apply_required_netem loss "${LOSS_PCT}%"
    echo "[demo] applied packet loss ${LOSS_PCT}% to this container's egress"
    ;;
  latency)
    apply_required_netem delay "${DELAY_MS}ms" 5ms
    echo "[demo] applied ${DELAY_MS}ms egress delay to this container"
    ;;
  overload)
    # 0.02s ≈ 2,3 MB/s mỗi chiều: vượt card 10 Mbps (1,25 MB/s) -> băng thông 100% -> CRITICAL
    flood "${DEMO_FLOOD_INTERVAL:-0.02}" &
    ;;
  upload)
    # 0.045s ≈ 1,1 MB/s mỗi chiều: khoảng 85-90% card 10 Mbps -> WARNING băng thông
    flood "${DEMO_FLOOD_INTERVAL:-0.045}" &
    ;;
  lag)
    apply_netem delay "${DELAY_MS}ms" 10ms
    normal_traffic &
    ;;
  loss)
    apply_netem loss "${LOSS_PCT}%"
    normal_traffic &
    ;;
  lag_loss)
    apply_netem delay "${DELAY_MS}ms" 10ms loss "${LOSS_PCT}%"
    normal_traffic &
    ;;
  *)
    normal_traffic &
    ;;
esac

SERVER_PORT="${SERVER_PORT:-9999}"

# Giới hạn RAM cho JVM để chạy được nhiều container trên một máy (mặc định ~45 MB/container)
# shellcheck disable=SC2086
exec java ${JAVA_OPTS:--Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1} \
  -Dserver.host="$SERVER_HOST" \
  -Dserver.port="$SERVER_PORT" \
  -Dagent.token="${AGENT_TOKEN:-}" \
  -jar /app/agent.jar
