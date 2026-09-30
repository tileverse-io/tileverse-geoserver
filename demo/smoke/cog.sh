#!/usr/bin/env bash
#
# Smoke check for GeoServer's community COG modules, against a running demo (`make demo-up`): WMS
# renders the sample Cloud Optimized GeoTIFF published in the cog workspace, over HTTP and S3.
# Needs no DuckDB.

set -euo pipefail

SMOKE_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=demo/smoke/lib.sh
. "$SMOKE_DIR/lib.sh"

require_geoserver

# Renders cog:<layer> over the sample's extent and requires a PNG back.
render_sample() {
    local layer=$1
    local out=/tmp/cog-$layer.png
    curl -s -o "$out" "$BASE/cog/wms?service=WMS&version=1.1.1&request=GetMap&layers=cog:$layer\
&bbox=-180,-90,180,90&width=400&height=200&srs=EPSG:4326&format=image/png" \
        || fail "cog:$layer GetMap could not be fetched from $BASE"
    local kind
    kind=$(file -b "$out")
    echo "cog:$layer -> $kind"
    case "$kind" in
        "PNG image data"*) ;;
        *) fail "cog:$layer did not render a PNG ($kind)" ;;
    esac
}

render_sample sample-community
render_sample sample-community-s3

echo "COG checks passed."
