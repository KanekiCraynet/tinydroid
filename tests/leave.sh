#!/bin/bash
# leave.sh <tinydroid binary> <image>: apps that go away and come back: what they have kept, and what the system tells them about their end.
B=$(realpath "$1"); I=$(realpath "$2"); cd "$(dirname "$0")/.."; T=$(mktemp -d); N=0; F=0
ok() { if eval "$2"; then N=$((N + 1)); else F=$((F + 1)); echo "FAILED: $1"; tail -${L:-6} $T/log | cut -c1-200; fi; }
mkdir -p $T/d/data/app; cp target/suite.apk $T/d/data/app/
# accounts that an app keeps by itself, from one life to the next
own() { $B --sys $I --data $T/d --log 4 --open '/data/app/suite.apk intent:#Intent;component=id.tinydroid.suite/.AccountTest%24Fixed;end' --script "wait 1500" > $T/log 2>&1; }
own; ok "nobody has signed in with the app" "grep -q 'accounts: 0$' $T/log"
own; ok "and then somebody has" "grep -q 'accounts: 1 Tetap Ada pass-w0rd \"é\" 77 t-1$' $T/log"
ok "nobody else can read them" "[ \$(stat -c %a $T/d/data/system/app-accounts) = 600 ]"
# the folder of an older version, which had other names: accounts, settings and the number of the device are the same. What only that version knew nobody says a word about, and nobody throws it away
(cd $T/d && mv data/system/app-accounts data/system/akun-aplikasi && rm -f data/system/seed data/system/prefs && printf %032d 7 > data/system/benih && printf 'google=1\ntoko=1\naman=1\n' > data/system/setelan && echo lama > data/system/akun); own
ok "what an older version has left" "grep -q 'accounts: 1 Tetap Ada ' $T/log && ! grep -qiE 'google|toko' $T/log && [ \"\$(grep -xE 'google=1|toko=1|safe=1' $T/d/data/system/prefs | sort | xargs) \$(cat $T/d/data/system/akun $T/d/data/system/seed | xargs)\" = 'google=1 safe=1 toko=1 lama $(printf %032d 7)' ]"
# an app that falls ends, even if what it fell with cannot be printed
$B --sys $I --data $T/e --log 4 --prop debug.fall=1 target/suite.apk --script "wait 6000; say still there" > $T/log 2>&1
ok "an app that falls ends" "grep -q '^exit 10' $T/log && ! grep -q 'still there' $T/log"
# somebody goes home and comes back: what an app has kept is there again, but for what cannot be read
$B --sys $I --data $T/f --log 4 --open '/data/app/suite.apk intent:#Intent;component=id.tinydroid.suite/.Repeat%24Rest;end' --app target/suite.apk --script "wait 1500; key 3; wait 1000; app id.tinydroid.suite; wait 1500" > $T/log 2>&1
ok "a page comes back with what can be read" "grep -q 'rest: 5 false text \[1, two\] false false ends 13$' $T/log && ! grep -q '^ *[0-9.]* Crash' $T/log"
$B --sys $I --data $T/g --log 4 --open '/data/app/suite.apk intent:#Intent;component=id.tinydroid.suite/.Repeat%24Below;end' --app target/suite.apk --script "wait 1500; key 3; wait 1000; app id.tinydroid.suite; wait 1500" > $T/log 2>&1
ok "and with it the page that is seen behind it" "[ \"\$(grep -oE '(below|above): .*' $T/log | paste -sd'|')\" = 'below: new|above: new|below: stopped|above: again|below: again' ]"
# an app that cannot live with what it has kept opens anew, once, and nobody is told that it has stopped
$B --sys $I --data $T/h --log 4 --open '/data/app/suite.apk intent:#Intent;component=id.tinydroid.suite/.Repeat%24Fail;end' --app target/suite.apk --script "wait 1500; key 3; wait 1000; app id.tinydroid.suite; wait 3000; say still there" > $T/log 2>&1
ok "an app that falls when it is brought back opens anew" "[ \$(grep -c 'falls: again' $T/log) = 1 ] && [ \$(grep -c 'it opens anew' $T/log) = 1 ] && ! grep -q '^ *[0-9.]* Crash' $T/log && grep -q 'Open(\"/data/app/suite.apk\")' $T/log && grep -q 'still there' $T/log"
$B --sys $I --data $T/h --log 4 --open '/data/app/suite.apk intent:#Intent;component=id.tinydroid.suite/.Repeat%24Fail;end' --app target/suite.apk --script "wait 1500" > $T/log2 2>&1
ok "and can ask why it ended" "grep -q 'falls: new ends$' $T/log && grep -q 'falls: again ends 13$' $T/log && grep -q 'falls: new ends 4 13$' $T/log2"
# an app that has all forgotten that it has stored ends with that, and begins the next time as if it had never been there
for i in 1 2; do $B --sys $I --data $T/j --log 4 --open '/data/app/suite.apk intent:#Intent;component=id.tinydroid.suite/.Answers%24Forgets;end' --app target/suite.apk --script "wait 2500; say at home" >> $T/log3 2>&1; done
ok "an app that forgets itself" "[ \$(grep -c 'forgets: new true false$' $T/log3) = 2 ] && [ \$(grep -c 'at home' $T/log3) = 2 ] && ! grep -q 'forgets: old' $T/log3 && [ ! -e $T/j/data/user/0/id.tinydroid.suite/files/note ]"
# the name of an app on the home screen is in the language of the device, also if it came when that was another one
H=target/hello.apk; [ -f $H ] && [ -z "$(find tests/hello -newer $H -type f)" ] || bash tests/apk.sh tests/hello $H > /dev/null; mkdir -p $T/i/data/app; cp $H $T/i/data/app/
name() { $B --sys $I --data $T/i --log 4 --locale $1 --script "until tinydroid.home 20000; wait 3000" >> $T/log 2>&1; sed -n 3p $T/i/data/system/apps/data-app-hello.apk.txt; }
ok "the home screen names an app in the language of the device" "[ \"\$(name en-US), \$(name id-ID), \$(name en-US)\" = 'Hello Tinydroid, Salam Tinydroid, Hello Tinydroid' ]"
rm -rf $T; echo "$N ok, $F failed"; [ $F = 0 ]
