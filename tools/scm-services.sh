#!/usr/bin/env bash
# Start / stop / inspect the Rollingstone SCM services in the background.
#
#   tools/scm-services.sh start   [service...]   start (all when none named), wait for /actuator/health UP
#   tools/scm-services.sh stop    [service...]   stop what this script started (reverse order)
#   tools/scm-services.sh restart [service...]
#   tools/scm-services.sh status                 port, pid, health of every service + infrastructure
#   tools/scm-services.sh logs    <service>      follow a service's log (Ctrl-C to leave)
#   tools/scm-services.sh build   [service...]   mvn package / uv sync (refuses while that service is running)
#
# Service names: platform audit gateway reference enterprise item supplier warehouse customer carrier store inventory purchase-order inbound order-management warehouse-outbound shipping mcp-gateway approval-inbox llm-gateway agent-runtime ai-audit ai-workers (or "all").
#
# Logs and pid files: <repo>/logs/<service>.log and .pid (both git-ignored).
# Every jar runs from its own module folder, because it reads ../../infrastructure/.env.
# mcp-gateway, approval-inbox, llm-gateway, agent-runtime, ai-audit and ai-workers are Python: each runs from platform-services/<module>/.venv (created with `uv sync`, needs uv and Python 3.12).
# MySQL (3306) and Keycloak (8080) run standalone and are only checked, never started.
# Kafka (9094) runs in Docker: `start` launches Docker Desktop and `docker compose up -d kafka` if needed.
# Extra JVM options: SCM_JAVA_OPTS="-Xmx512m" tools/scm-services.sh start

set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG_DIR="$ROOT/logs"
HEALTH_TIMEOUT="${SCM_HEALTH_TIMEOUT:-240}"   # seconds to wait for all services to report UP
JAVA_OPTS="${SCM_JAVA_OPTS:-}"

# name:port:module   (start order; stop runs in reverse)
SERVICES="
platform:7101:platform-management-service
audit:7102:audit-service
gateway:7100:api-gateway
reference:7103:reference-data-service
enterprise:7104:enterprise-service
item:7105:item-service
supplier:7106:supplier-service
warehouse:7107:warehouse-config-service
customer:7108:customer-master-service
carrier:7109:carrier-master-service
store:7110:store-master-service
inventory:7111:inventory-service
purchase-order:7112:purchase-order-service
inbound:7113:inbound-service
order-management:7114:order-management-service
warehouse-outbound:7115:warehouse-outbound-service
shipping:7116:shipping-service
mcp-gateway:7117:mcp-gateway
approval-inbox:7118:approval-inbox
llm-gateway:7119:llm-gateway
agent-runtime:7120:agent-runtime
ai-audit:7121:ai-audit
ai-workers:7122:ai-workers
"

if [ -t 1 ]; then G=$'\e[32m'; R=$'\e[31m'; Y=$'\e[33m'; B=$'\e[1m'; N=$'\e[0m'; else G=; R=; Y=; B=; N=; fi
ok()   { printf '  %s✔%s %s\n' "$G" "$N" "$*"; }
warn() { printf '  %s!%s %s\n' "$Y" "$N" "$*"; }
err()  { printf '  %s✘%s %s\n' "$R" "$N" "$*"; }

all_names()  { echo "$SERVICES" | awk -F: 'NF{print $1}'; }
field()      { echo "$SERVICES" | awk -F: -v n="$1" -v f="$2" '$1==n{print $f}'; }
port_of()    { field "$1" 2; }
module_of()  { field "$1" 3; }
jar_of()     { echo "$ROOT/platform-services/$(module_of "$1")/target/$(module_of "$1")-1.0.0-SNAPSHOT.jar"; }
is_python()  { [ -f "$ROOT/platform-services/$(module_of "$1")/pyproject.toml" ]; }
venv_bin_of() { echo "$ROOT/platform-services/$(module_of "$1")/.venv/bin/$(module_of "$1")"; }
marker_of()  { if is_python "$1"; then echo "bin/$(module_of "$1")"; else echo "$(module_of "$1")-1.0.0-SNAPSHOT.jar"; fi; }
UV="$(command -v uv 2>/dev/null || echo "$HOME/.local/bin/uv")"
pidfile_of() { echo "$LOG_DIR/$1.pid"; }

port_open()     { nc -z -w2 127.0.0.1 "$1" >/dev/null 2>&1; }
listener_pid()  { lsof -nP -iTCP:"$1" -sTCP:LISTEN -t 2>/dev/null | head -1; }
health()        { curl -s -m 3 "http://localhost:$1/actuator/health" 2>/dev/null | grep -o '"status":"[A-Z_]*"' | head -1 | cut -d'"' -f4; }

# pid of this service's jar if it is running (pid file first, then whoever listens on its port with that jar)
running_pid() {
  local name="$1" jar pid
  jar="$(marker_of "$name")"
  pid="$(cat "$(pidfile_of "$name")" 2>/dev/null)"
  if [ -n "$pid" ] && ps -o command= -p "$pid" 2>/dev/null | grep -q "$jar"; then echo "$pid"; return; fi
  pid="$(listener_pid "$(port_of "$name")")"
  if [ -n "$pid" ] && ps -o command= -p "$pid" 2>/dev/null | grep -q "$jar"; then echo "$pid"; return; fi
}

validate() {  # runs in the main shell, so a bad name aborts the whole command before anything is touched
  local n
  for n in "$@"; do
    [ "$n" = all ] && continue
    [ -n "$(port_of "$n")" ] || { err "unknown service '$n' - use: $(all_names | tr '\n' ' ')all" >&2; exit 2; }
  done
}

resolve() {   # turn (validated) arguments into the ordered service list
  local want=" $* " n out=""
  if [ $# -eq 0 ] || [ "$want" = " all " ]; then all_names; return; fi
  for n in $(all_names); do case "$want" in *" $n "*) out="$out $n";; esac; done
  echo $out
}

ensure_kafka() {
  if port_open 9094; then ok "Kafka     :9094 up"; return 0; fi
  if ! docker info >/dev/null 2>&1; then
    warn "Docker is not running - opening Docker Desktop"
    open -a Docker || { err "could not open Docker Desktop"; return 1; }
    local i=0; until docker info >/dev/null 2>&1; do i=$((i+2)); [ $i -ge 120 ] && { err "Docker did not start in 120s"; return 1; }; sleep 2; done
    ok "Docker is up"
  fi
  (cd "$ROOT/infrastructure" && docker compose up -d kafka >/dev/null 2>&1) || { err "docker compose up kafka failed"; return 1; }
  local i=0; until port_open 9094 && [ "$(docker inspect -f '{{.State.Health.Status}}' scm-kafka 2>/dev/null)" = healthy ]; do
    i=$((i+2)); [ $i -ge 120 ] && { err "Kafka not healthy after 120s (docker logs scm-kafka)"; return 1; }; sleep 2
  done
  ok "Kafka     :9094 started"
}

preflight() {
  echo "${B}Infrastructure${N}"
  local bad=0
  if port_open 3306; then ok "MySQL     :3306 up"; else err "MySQL :3306 is down - start your standalone MySQL"; bad=1; fi
  if port_open 8080; then ok "Keycloak  :8080 up"; else err "Keycloak :8080 is down - start your standalone Keycloak"; bad=1; fi
  ensure_kafka || bad=1
  [ -f "$ROOT/infrastructure/.env" ] || { err "infrastructure/.env missing"; bad=1; }
  return $bad
}

cmd_start() {
  local names; names="$(resolve "$@")"
  preflight || { err "fix the infrastructure above, then run start again"; exit 1; }
  mkdir -p "$LOG_DIR"
  echo "${B}Starting${N}"
  local started="" n port jar pid other
  for n in $names; do
    port="$(port_of "$n")"; jar="$(jar_of "$n")"
    if pid="$(running_pid "$n")" && [ -n "$pid" ]; then ok "$n :$port already running (pid $pid)"; continue; fi
    if other="$(listener_pid "$port")" && [ -n "$other" ]; then
      warn "$n :$port is held by pid $other ($(ps -o comm= -p "$other" | xargs basename)) - IntelliJ run? skipped"; continue
    fi
    if is_python "$n"; then
      if [ ! -x "$(venv_bin_of "$n")" ]; then
        warn "$n: no virtual environment yet - uv sync"
        (cd "$ROOT/platform-services/$(module_of "$n")" && "$UV" sync -q) || { err "$n: uv sync failed (is uv installed?)"; continue; }
      fi
    elif [ ! -f "$jar" ]; then
      warn "$n: no jar yet - building"
      (cd "$ROOT/platform-services/$(module_of "$n")" && mvn -q -DskipTests package) || { err "$n: build failed"; continue; }
    fi
    # each run gets a fresh log; the previous one is kept as .log.1
    [ -f "$LOG_DIR/$n.log" ] && mv -f "$LOG_DIR/$n.log" "$LOG_DIR/$n.log.1"
    # cd and launch as separate statements, so $! is the java process itself and not a wrapper shell
    if is_python "$n"; then
      (cd "$ROOT/platform-services/$(module_of "$n")" || exit 1
       nohup "$(venv_bin_of "$n")" >"$LOG_DIR/$n.log" 2>&1 &
       echo $! >"$(pidfile_of "$n")")
    else
      (cd "$ROOT/platform-services/$(module_of "$n")" || exit 1
       nohup java $JAVA_OPTS -jar "$jar" >"$LOG_DIR/$n.log" 2>&1 &
       echo $! >"$(pidfile_of "$n")")
    fi
    ok "$n :$port launched (pid $(cat "$(pidfile_of "$n")"), log logs/$n.log)"
    started="$started $n"
  done
  [ -n "$started" ] || { cmd_status; return; }

  echo "${B}Waiting for health (up to ${HEALTH_TIMEOUT}s)${N}"
  local waiting="$started" t=0 still h failed=0
  while [ -n "$waiting" ] && [ $t -lt "$HEALTH_TIMEOUT" ]; do
    sleep 3; t=$((t+3)); still=""
    for n in $waiting; do
      port="$(port_of "$n")"
      if [ -z "$(running_pid "$n")" ]; then
        err "$n :$port exited during start - last lines of logs/$n.log:"; tail -15 "$LOG_DIR/$n.log" | sed 's/^/      /'; failed=1; continue
      fi
      h="$(health "$port")"
      if [ "$h" = UP ]; then ok "$n :$port UP (${t}s)"; else still="$still $n"; fi
    done
    waiting="$still"
  done
  for n in $waiting; do err "$n :$(port_of "$n") not UP after ${HEALTH_TIMEOUT}s (health: $(health "$(port_of "$n")"))  - see logs/$n.log"; failed=1; done
  [ $failed -eq 0 ] && echo "${G}${B}All requested services are UP.${N}"
  return $failed
}

cmd_stop() {
  local names rev="" n pid port i other
  names="$(resolve "$@")"
  for n in $names; do rev="$n $rev"; done
  echo "${B}Stopping${N}"
  for n in $rev; do
    port="$(port_of "$n")"; pid="$(running_pid "$n")"
    if [ -z "$pid" ]; then
      if other="$(listener_pid "$port")" && [ -n "$other" ]; then
        warn "$n :$port is run by pid $other, not by this script (IntelliJ?) - left alone"
      else
        ok "$n :$port not running"
      fi
      rm -f "$(pidfile_of "$n")"; continue
    fi
    kill "$pid" 2>/dev/null   # SIGTERM: Spring and uvicorn shut down gracefully
    i=0; while kill -0 "$pid" 2>/dev/null && [ $i -lt 30 ]; do sleep 1; i=$((i+1)); done
    if kill -0 "$pid" 2>/dev/null; then kill -9 "$pid" 2>/dev/null; warn "$n :$port killed (did not stop in 30s)"; else ok "$n :$port stopped"; fi
    rm -f "$(pidfile_of "$n")"
  done
}

cmd_status() {
  echo "${B}Infrastructure${N}"
  port_open 3306 && ok "MySQL     :3306 up" || err "MySQL     :3306 down"
  port_open 8080 && ok "Keycloak  :8080 up" || err "Keycloak  :8080 down"
  port_open 9094 && ok "Kafka     :9094 up" || err "Kafka     :9094 down"
  echo "${B}Services${N}"
  local n port pid other h
  for n in $(all_names); do
    port="$(port_of "$n")"; pid="$(running_pid "$n")"; h="$(health "$port")"
    if [ -n "$pid" ]; then
      [ "$h" = UP ] && ok "$(printf '%-10s :%s pid %-6s %s' "$n" "$port" "$pid" "$h")" || warn "$(printf '%-10s :%s pid %-6s %s' "$n" "$port" "$pid" "${h:-starting}")"
    elif other="$(listener_pid "$port")" && [ -n "$other" ]; then
      warn "$(printf '%-10s :%s pid %-6s %s (not started by this script)' "$n" "$port" "$other" "${h:-?}")"
    else
      err "$(printf '%-10s :%s stopped' "$n" "$port")"
    fi
  done
}

cmd_build() {
  local names n; names="$(resolve "$@")"
  for n in $names; do
    if [ -n "$(listener_pid "$(port_of "$n")")" ]; then
      err "$n is running on :$(port_of "$n") - stop it first (rebuilding a running jar breaks it)"; continue
    fi
    echo "${B}Building $n${N}"
    if is_python "$n"; then
      (cd "$ROOT/platform-services/$(module_of "$n")" && "$UV" sync -q) && ok "$n: virtual environment in sync" || err "$n uv sync failed"
    else
      (cd "$ROOT/platform-services/$(module_of "$n")" && mvn -q -DskipTests package) && ok "$n built" || err "$n build failed"
    fi
  done
}

[ $# -gt 1 ] && case "$1" in start|stop|restart|build) validate "${@:2}";; esac
case "${1:-}" in
  start)   shift; cmd_start "$@" ;;
  stop)    shift; cmd_stop "$@" ;;
  restart) shift; cmd_stop "$@"; cmd_start "$@" ;;
  status)  cmd_status ;;
  logs)    [ -n "${2:-}" ] && [ -n "$(port_of "$2")" ] || { err "usage: $0 logs <service>"; exit 2; }; tail -n 100 -f "$LOG_DIR/$2.log" ;;
  build)   shift; cmd_build "$@" ;;
  *)       sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
