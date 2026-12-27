#!/bin/sh
# Runs folders of the Web Platform Tests. KITEWEB_WPT is a checkout of web-platform-tests/wpt.
#   wpt/run.sh engine "dom html/syntax" [regex]   the engine alone, reads the files itself
#   wpt/run.sh full "fetch cookies" [regex]       with host, network and player, needs the server
#   wpt/run.sh look "css/css-text" [regex]        reference tests, which compare pictures
#   wpt/run.sh serve                              starts the server of the tests with serve.json
# OUT is the folder for the results (wpt/results without it), LINES_PER_FILE how many failures a file lists.
set -e
cd "$(dirname "$0")/.."
: "${KITEWEB_WPT:?is the path of a checkout of web-platform-tests/wpt}"
export KITEWEB_WPT KITEWEB_WPT_ONLY="${3:-.}" KITEWEB_WPT_OUT="${OUT:-$PWD/wpt/results}" KITEWEB_WPT_LINES="${LINES_PER_FILE:-3}"
case "$1" in
  engine) KITEWEB_WPT_FOLDERS="$2" ./kotlin test -p jvm -m kiteweb-engine --include-classes='*WptTest' ;;
  full) KITEWEB_WPT_FOLDERS="$2" ./kotlin test -p jvm -m kiteweb-media --include-classes='*HostWptTest' ;;
  look) KITEWEB_REF_FOLDERS="$2" ./kotlin test -p jvm -m kiteweb-engine --include-classes='*RefTest' ;;
  serve) c="$PWD/wpt/serve.json"; cd "$KITEWEB_WPT" && exec python3 wpt serve --config "$c" ;;
  *) sed -n '2,7p' wpt/run.sh; exit 1 ;;
esac
