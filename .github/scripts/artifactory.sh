#!/usr/bin/env bash
# One call to Artifactory, each under pinned_retry as a whole, so every attempt opens its own standard input: the token
# reaches curl there, never as an argument, in a file or in a log.
#   artifactory.sh put <file> <directory url>   with JF_ACCESS_TOKEN in the environment
#   artifactory.sh get <url> <file>       read without a token
set -euo pipefail
case ${1:-} in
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
        echo "usage: artifactory.sh put <file> <directory url> | get <url> <file>" >&2
        exit 2 ;;
esac
