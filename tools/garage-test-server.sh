#!/usr/bin/env bash
# A throwaway S3 server (Garage, as the real cloud library uses) for the cloud tests, in Docker.
#
#   tools/garage-test-server.sh start   # starts it, prints the CAVING_S3_TEST settings (JSON)
#   tools/garage-test-server.sh stop    # removes it and its data
#
# It listens on 127.0.0.1:3900 only, with a bucket "caving-test" and a new random key each time.
#   export CAVING_S3_TEST="$(tools/garage-test-server.sh start)"
set -euo pipefail

NAME=caving-test-garage
IMAGE=dxflrs/garage:v2.1.0
DIR="${TMPDIR:-/tmp}/$NAME"
G() { docker exec "$NAME" /garage "$@" 2>/dev/null; }

case "${1:-}" in
start)
    docker rm -f "$NAME" >/dev/null 2>&1 || true
    rm -rf "$DIR" && mkdir -p "$DIR"
    cat > "$DIR/garage.toml" <<EOF
metadata_dir = "/var/lib/garage/meta"
data_dir = "/var/lib/garage/data"
db_engine = "sqlite"
replication_factor = 1
rpc_bind_addr = "[::]:3901"
rpc_public_addr = "127.0.0.1:3901"
rpc_secret = "$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"

[s3_api]
s3_region = "garage"
api_bind_addr = "[::]:3900"
root_domain = ".s3.garage.localhost"
EOF
    docker run -d --name "$NAME" -p 127.0.0.1:3900:3900 -v "$DIR/garage.toml:/etc/garage.toml:ro" "$IMAGE" >/dev/null
    for _ in $(seq 1 30); do G status | grep -q 127.0.0.1:3901 && break; sleep 1; done
    node=$(G status | awk '/127.0.0.1:3901/ { print $1 }')
    G layout assign -z dc1 -c 1G "$node" >/dev/null
    G layout apply --version 1 >/dev/null
    G bucket create caving-test >/dev/null
    G key create caving-test-key >/dev/null
    G bucket allow --read --write --owner caving-test --key caving-test-key >/dev/null
    info=$(G key info caving-test-key --show-secret)
    access=$(echo "$info" | grep -oE 'GK[0-9a-f]+' | head -1)
    secret=$(echo "$info" | awk '/Secret key/ { print $NF }')
    printf '{"endpoint":"http://127.0.0.1:3900","region":"garage","bucket":"caving-test","prefix":"","access_key":"%s","secret_key":"%s"}\n' "$access" "$secret"
    ;;
stop)
    docker rm -f "$NAME" >/dev/null 2>&1 || true
    rm -rf "$DIR"
    ;;
*)
    echo "usage: $0 start|stop" >&2
    exit 2
    ;;
esac
