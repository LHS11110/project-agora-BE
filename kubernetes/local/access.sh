#!/bin/sh
# Gives each canvas its own namespace and a short-lived token limited to it.
# Spring leaves /requests/<canvas>.request when it has no valid token for a canvas,
# and /requests/<canvas>.remove once a canvas was deleted.
set -u
umask 077
GROUP=10001   # the group Spring runs as
REFRESH=1200  # seconds; tokens live for an hour

k() { if [ -n "${KUBE_SERVER:-}" ]; then kubectl --server="$KUBE_SERVER" "$@"; else kubectl "$@"; fi; }
valid() { case "$1" in ''|0*|*[!0-9]*) return 1;; esac; [ ${#1} -le 10 ]; }

publish() { # file name; content on standard input
  cat > "/credentials/.$1.new" && [ -s "/credentials/.$1.new" ] &&
    chown 0:$GROUP "/credentials/.$1.new" && chmod 0640 "/credentials/.$1.new" && mv "/credentials/.$1.new" "/credentials/$1"
}

prepare() {
  sed "s/CANVAS_ID/$1/g" /canvas.yaml | k apply -f - >/dev/null &&
    k -n "agora-canvas-$1" create token agora-deploy --duration=1h | publish "$1.token" || { echo "canvas $1: access was not prepared" >&2; return 1; }
}

chown 0:$GROUP /credentials && chmod 0750 /credentials
# Without CAP_FOWNER the mode can only be set while the directory is still ours.
[ "$(stat -c %u /requests)" = "$GROUP" ] || { chmod 0770 /requests && chown $GROUP:$GROUP /requests; }
until k config view --raw -o 'jsonpath={.clusters[0].cluster.certificate-authority-data}' | base64 -d | publish ca.crt; do sleep 2; done

next=0
while :; do
  for file in /requests/*.remove /requests/*.request; do
    [ -e "$file" ] || continue
    name=${file##*/}; id=${name%.*}
    rm -f "$file"
    valid "$id" || continue
    case "$name" in
      *.remove) rm -f "/credentials/$id.token"; k delete namespace "agora-canvas-$id" --ignore-not-found --wait=false;;
      *) echo "canvas $id: preparing"; prepare "$id";;
    esac
  done
  now=$(date +%s)
  if [ "$now" -ge "$next" ]; then
    next=$((now + REFRESH))
    for file in /credentials/*.token; do
      [ -e "$file" ] || continue
      id=${file##*/}; id=${id%.token}
      valid "$id" || continue
      # A cluster that is only just starting refuses: try again soon, before the token ends.
      prepare "$id" || next=$((now + 10))
    done
  fi
  sleep 1
done
