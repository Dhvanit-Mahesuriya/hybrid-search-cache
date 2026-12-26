"""Builds the M6 program once and copies it to a fixed folder outside the repository (D19, check f).

Usage (from the repository root): python measure/make_fixed_copy.py <target root> <Gradle script>
  python measure/make_fixed_copy.py D:/Projects/Project-1/m6-program ../gw.sh

It refuses to run if the working tree has any change, builds with --offline, and writes <target root>/<commit>/:
  lib/            the jars of the program
  run_m6.py       the driver of the 40 runs
  M6-MANIFEST.txt the commit and the SHA-256 of every jar (each run checks it, M6Main/FixedCopy)
  M6-DRIVER.txt   the SHA-256 of run_m6.py (the driver checks itself)
Every file is then made read-only. An existing folder is never overwritten.
"""
import hashlib
import os
import shutil
import stat
import subprocess
import sys


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 16), b""):
            h.update(block)
    return h.hexdigest()


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout.strip()


def main():
    target_root, gradle = sys.argv[1], sys.argv[2]
    if git("status", "--porcelain"):
        sys.exit("the working tree has changes: commit them first")
    commit = git("describe", "--always", "--dirty")
    if commit.endswith("-dirty"):
        sys.exit("dirty: " + commit)
    target = os.path.join(target_root, commit)
    if os.path.exists(target):
        sys.exit(f"{target} exists already; it is never overwritten")
    build = subprocess.run(["bash", gradle, "--offline", ":measure:installDist", "--rerun-tasks"], capture_output=True, text=True,
                           encoding="utf-8", errors="replace")
    if build.returncode != 0 or "BUILD SUCCESSFUL" not in build.stdout:
        print(build.stdout[-3000:], build.stderr[-3000:])
        sys.exit("the build failed")
    if git("status", "--porcelain"):
        sys.exit("the build changed the working tree")
    lib = os.path.join("measure", "build", "install", "measure", "lib")
    os.makedirs(os.path.join(target, "lib"))
    lines = [f"commit {commit}"]
    for jar in sorted(os.listdir(lib)):
        shutil.copy2(os.path.join(lib, jar), os.path.join(target, "lib", jar))
        lines.append(f"sha256 {sha256(os.path.join(target, 'lib', jar))} {jar}")
    with open(os.path.join(target, "M6-MANIFEST.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    shutil.copy2(os.path.join("measure", "run_m6.py"), os.path.join(target, "run_m6.py"))
    with open(os.path.join(target, "M6-DRIVER.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write(f"commit {commit}\nsha256 {sha256(os.path.join(target, 'run_m6.py'))} run_m6.py\n")
    for folder, _, files in os.walk(target):
        for name in files:
            os.chmod(os.path.join(folder, name), stat.S_IREAD)
    print(f"fixed copy of {commit} in {target}")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
