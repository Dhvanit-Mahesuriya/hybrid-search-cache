#!/usr/bin/env bash
# The timed measurements of D19, sections 3 to 6, one after another (D19 section 11).
# Usage, from the repository root, at a committed and clean commit, after installDist:
#   bash measure/run_system.sh D:/Projects/Project-1/m6-program D:/Projects/Project-1/data D:/Projects/Project-1/m6-runs/system
# The build is copied to <program root>/system-<commit> first, so code edited later cannot change a running measurement.
# A finished mode (its output file exists) is skipped on a restart. The log is <out>/log.txt.
set -euo pipefail
root=$1; data=$2; out=$3
case "$out" in D:*|d:*) ;; *) echo "results go to D: only" >&2; exit 2 ;; esac
if [ -n "$(git status --porcelain)" ]; then echo "the working tree is not clean" >&2; exit 2; fi
commit=$(git describe --always --dirty)
program="$root/system-$commit"
if [ ! -d "$program" ]; then
  mkdir -p "$program"
  cp -r measure/build/install/measure/lib "$program/lib"
  chmod -R a-w "$program"
fi
mkdir -p "$out" "$out/work"
log="$out/log.txt"
note() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" | tee -a "$log"; }
load() {
  powershell -NoProfile -Command "\$c=(Get-CimInstance Win32_Processor | Measure-Object LoadPercentage -Average).Average; \$m=[math]::Round((Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory/1024); \"cpu \$c% free \$m MB\"" | tr -d '\r'
}
run() {
  name=$1; shift
  if [ -f "$out/$name.txt" ]; then note "skip $name (done)"; return; fi
  note "start $name ($(load)) commit $commit"
  if java -Xmx1g -XX:+ExitOnOutOfMemoryError "$@" -cp "$program/lib/*" hybridcache.sim.M6System "${MODE[@]}" \
       --data "$data" --work "$out/work" --out "$out/$name.part" > "$out/$name.stdout.txt" 2>&1; then
    mv "$out/$name.part" "$out/$name.txt"
    note "end $name: ok ($(load))"
  else
    note "end $name: FAILED, see $name.stdout.txt"; exit 1
  fi
}
MODE=(refresh); run refresh
MODE=(memory); run memory
MODE=(speed); run speed
MODE=(speed); run speed-vector --add-modules jdk.incubator.vector
MODE=(lock); run lock
note "all done"
