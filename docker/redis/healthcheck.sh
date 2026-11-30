#!/bin/sh
set -eu
# Credentials travel on stdin, never in arguments or environment variables.
password=$(cat /run/secrets/redis_monitor_password)
response=$(printf 'AUTH redis-monitor %s\nPING\n' "$password" | redis-cli --raw -e 2>/dev/null)
test "$response" = "$(printf 'OK\nPONG')"
