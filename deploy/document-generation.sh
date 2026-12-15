#!/bin/sh
# Local, offline rehearsal. Input is a frozen tree of private objects, without keys.
set -eu
umask 077
[ "$#" -eq 3 ] || exit 2
mode=$1
source=$(realpath "$2")
target=$(realpath "$(dirname "$3")")/$(basename "$3")
[ -d "$source" ] && [ "$source" != / ] || exit 2
case "$target/" in "$source/"*) exit 2 ;; esac
inventory() (
    cd "$1"
    find . ! -type d ! -type f -print > "$target/unsupported"
    [ ! -s "$target/unsupported" ] || exit 3
    find . -type f -print0 > "$target/files"
    [ -s "$target/files" ] || exit 4
    LC_ALL=C sort -z "$target/files" > "$target/sorted"
    xargs -0 sha256sum < "$target/sorted"
)
case "$mode" in
    backup) tree=$source ;;
    restore)
        [ -f "$source/COMPLETE" ] && [ ! -L "$source/objects" ] || exit 5
        tree=$source/objects ;;
    *) exit 2 ;;
esac
mkdir "$target"
inventory "$tree" > "$target/SHA256SUMS"
if [ "$mode" = restore ]; then
    cmp "$source/SHA256SUMS" "$target/SHA256SUMS"
fi
mkdir "$target/objects"
cp -R "$tree/." "$target/objects/"
inventory "$target/objects" > "$target/copied"
cmp "$target/SHA256SUMS" "$target/copied"
rm "$target/files" "$target/sorted" "$target/unsupported" "$target/copied"
touch "$target/COMPLETE"
sha256sum "$target/SHA256SUMS"
