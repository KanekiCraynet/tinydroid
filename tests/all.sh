#!/bin/bash
# all.sh [which ...]: the tests, one after the other, because a computer has one device: a line for each, and what went wrong. Without names all of them.
#   one suite adb split link leave             look at the clock, so they run first and nothing else runs with them
#   plain                                         suite with a program as in a package, which has no options for tests
#   suite2 suite3 kill broken save save-broken patch (translated Java from files) services random gc              suite2: with several hands, which come and go as often as they can; suite3: many collections, and a look at every reference, and classes in other places (near.rs); both: pages of the Java heap are packed with a dictionary from the start (pack/heap.rs); random: random programs; gc: a few, with a collection after every object
#   lang (the texts and their translations), jit, and making the programs of random and gc   need no device, so they run beside those
# It ends with 1 if one of them went wrong. P=<profile> (quick), FIRST=<first random program>, N=<how many>, O=<folder for the logs> (target/tes)
cd "$(dirname "$0")/.."; . tools/dev/env.sh; export P=${P:-quick}
case "$P" in *[!A-Za-z0-9_./-]*|*..*) echo "P: no such profile: $P" >&2; exit 2;; esac
for g in "$@"; do case " lang one suite plain adb split link leave jit suite2 suite3 kill broken save save-broken patch services random gc " in *" $g "*) ;; *) echo "$g: no such group" >&2; exit 2;; esac; done
O=$(realpath -m "${O:-target/tes}")
case "$O" in */target/*|/tmp/*) ;; *) echo "O: refusing to clear logs in $O" >&2; exit 2;; esac
B=target/$P/tinydroid; mkdir -p "$O"; rm -f "$O"/*.log "$O/wrong"
A=$TOOLS/platform-tools/adb; [ -x $A ] || A=$(command -v adb); export ADB=${ADB:-$A} APPS=${APPS:-$TOOLS/fdroid}; W=" $* "; F=${FIRST:-1}; N=${N:-24}
[ -d "$APPS" ] || echo "Some tests open apps from F-Droid, and there are none in $APPS: tools/dev/fdroid.sh fetches them"
want() { [ "$W" = "  " ] || [[ "$W" = *" $1 "* ]]; }
run() { local n=$1 t=$SECONDS r; shift; "$@" > $O/$n.log 2>&1; r=$?; [ $r = 0 ] || echo $n >> $O/wrong; echo "== $n: exit $r, $((SECONDS - t)) s: $(tail -1 $O/$n.log | cut -c1-160)"; }
# only the programs a wanted group needs: lang and jit alone need no Android tools
need=; for g in one suite plain adb split link leave suite2 suite3 kill broken save save-broken patch services; do want $g && need=1; done
[ -z "$need" ] || for a in suite web; do [ -f target/$a.apk ] && [ -z "$(find tests/$a tests/apk.sh -newer target/$a.apk -type f)" ] || bash tests/apk.sh tests/$a target/$a.apk > $O/$a.apk.log 2>&1 || { echo "$a.apk: not built"; echo $a.apk >> $O/wrong; tail -5 $O/$a.apk.log; }; done
want lang && run lang python3 tests/lang.py
want one && run one env O=$O/one bash tests/one.sh
want suite && run suite bash tests/suite.sh
want plain && run plain bash -c "cargo build -q --profile $P -p tinydroid --no-default-features --target-dir target/plain && WEB=0 P=plain/$P bash tests/suite.sh"
want adb && run adb env -u P bash tests/adb.sh $B $SYS
want split && run split bash tests/split.sh
want link && run link bash tests/link.sh $B $SYS
want leave && run leave bash tests/leave.sh $B $SYS
J=; want jit && { run jit cargo test -j2 --profile $P -p tinydroid-core jit & J=$!; }
{ r=0; want random && { MAKE=1 bash tests/random.sh $F $N || r=1; }; want gc && { MAKE=1 bash tests/random.sh $((F + 100000)) 3 || r=1; }; exit $r; } > $O/programs.log 2>&1 & M=$!
want suite2 && run suite2 env MS=240000 T=300 TINYDROID_HANDS='4!' TINYDROID_JAVA=16 WEB=0 bash tests/suite.sh
want suite3 && run suite3 env MS=240000 T=300 TINYDROID_JAVA=16 TINYDROID_NEAR=3 TINYDROID_ANSWERS=1 TINYDROID_GC=512 TINYDROID_STEPS=300 WEB=0 bash tests/suite.sh
want kill && run kill bash tests/kill.sh 5
want broken && run broken bash tests/broken.sh $B
want save && run save bash tests/save.sh
want save-broken && run save-broken bash tests/save-broken.sh $B
want patch && run patch bash tests/patch.sh $B
want services && run services bash tests/services.sh
wait $M || { echo programs >> $O/wrong; echo "== programs: making them went wrong"; tail -5 $O/programs.log; }
want random && run random env O=$O/random bash tests/random.sh $F $N
want gc && run gc env O=$O/gc GC=24 bash tests/random.sh $((F + 100000)) 3
[ -z "$J" ] || wait $J || true # run() has already said so in $O/wrong
grep -hE -A3 '^(FAILED|BAD|seed )|: FAILED|^test .*FAILED|panicked' $O/*.log | cut -c1-240 | head -60
[ ! -f $O/wrong ]
