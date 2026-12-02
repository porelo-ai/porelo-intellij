#!/usr/bin/env bash
# One call to Artifactory, each under pinned_retry as a whole, so every attempt opens its own standard input: the token
# reaches curl there, never as an argument, in a file or in a log.
#   artifactory.sh probe <url>            prints the status, only 404, 200 or 206; anything else fails
#   artifactory.sh put <file> <directory url>   with JF_ACCESS_TOKEN in the environment
#   artifactory.sh get <url> <file>       read without a token
set -euo pipefail
case ${1:-} in
    probe)
        status="$(curl -sSL -o /dev/null -w '%{http_code}' -r 0-0 --connect-timeout 30 "$2")" || status=000
        case "$status" in
            404 | 200 | 206) echo "$status" ;;
            *) echo "$2 answered $status" >&2; exit 1 ;;
        esac ;;
    put)
        [ -n "${JF_ACCESS_TOKEN:-}" ] || { echo "::error::secret JF_ACCESS_TOKEN is not set"; exit 1; }
        printf 'header = "Authorization: Bearer %s"\n' "$JF_ACCESS_TOKEN" \
            | curl -fsS -K - -o /dev/null -T "$2" --connect-timeout 30 --speed-limit 1024 --speed-time 60 \
                -H "X-Checksum-Sha1: $(sha1sum "$2" | cut -d' ' -f1)" \
                -H "X-Checksum-Sha256: $(sha256sum "$2" | cut -d' ' -f1)" \
                "$3$(basename "$2")"
        echo "  put   $3$(basename "$2")" ;;
    get)
        curl -fsSL -o "$3" --connect-timeout 30 --speed-limit 1024 --speed-time 60 "$2" ;;
    *)
        echo "usage: artifactory.sh probe <url> | put <file> <directory url> | get <url> <file>" >&2
        exit 2 ;;
esac
