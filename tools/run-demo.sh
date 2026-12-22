#!/usr/bin/env bash
# The Phase 1 demo in one command: procure to ship through the six transactional services.
#
#   tools/run-demo.sh            start whatever the flow needs that is not running, then run the API demo
#   tools/run-demo.sh --check    only report which of those services are up (starts and runs nothing)
#   tools/run-demo.sh --ui       also drive the same flow through the six UIs (tools/ui-testing/crawl-end-to-end-demo-ui.py)
#
# Starting goes through tools/scm-services.sh: a service that already runs (also from an IDE) is left alone, and a jar is
# only built when it does not exist yet. MySQL and Keycloak must already be up; Kafka is started in Docker if needed.
# The walkthrough for doing the same by hand in the UIs: docs/demo-walkthrough.md.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NEEDED="platform audit enterprise item supplier warehouse customer carrier inventory purchase-order inbound order-management warehouse-outbound shipping"

check_only=0; ui=0; pass=()
for a in "$@"; do
  case "$a" in
    --check) check_only=1 ;;
    --ui) ui=1 ;;
    *) pass+=("$a") ;;
  esac
done

if [ "$check_only" = 1 ]; then
  "$ROOT/tools/scm-services.sh" status
  exit 0
fi

echo "== 1/2 services the demo passes through"
# shellcheck disable=SC2086
"$ROOT/tools/scm-services.sh" start $NEEDED

echo
echo "== 2/2 the demo: buy -> receive -> put away -> sell -> pick -> ship -> audit"
"$ROOT/tools/api-testing/run-end-to-end-demo.sh" ${pass[@]+"${pass[@]}"}

if [ "$ui" = 1 ]; then
  echo
  echo "== the same flow through the UIs"
  python3 "$ROOT/tools/ui-testing/crawl-end-to-end-demo-ui.py"
fi

echo
echo "Report: tools/api-testing/reports/end-to-end-demo.html"
