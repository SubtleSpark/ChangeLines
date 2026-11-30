"""macOS: python3 run.py '/path/to/IntelliJ IDEA.app' /path/to/ChangeLines-x.y.z.zip

Requires javac 21+ on PATH. Opens a real IDEA table in a fresh, temporary sandbox.
"""
import argparse
import datetime
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import zipfile


def git(repo, *args, **kwargs):
    return subprocess.run(["git", "-C", repo, *args], check=True, **kwargs)


def fixture(repo):
    repo.mkdir()
    git(repo, "init", "-qb", "main")
    commits = []
    for i in range(3000):
        value = f"{i}\n"
        commits.append(f"commit refs/heads/main\ncommitter Smoke <smoke@example.invalid> {1700000000+i} +0000\n"
                       f"data {len(str(i))}\n{i}\nM 100644 inline sample\ndata {len(value)}\n{value}\n")
    git(repo, "fast-import", "--quiet", input="".join(commits), text=True)
    git(repo, "restore", "--source=HEAD", "--staged", "--worktree", "sample")
    idea = repo / ".idea"
    idea.mkdir()
    (idea / "vcs.xml").write_text('<project version="4"><component name="VcsDirectoryMappings">'
                                 '<mapping directory="$PROJECT_DIR$" vcs="Git"/></component></project>')
    (idea / "modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
                                      '<module fileurl="file://$PROJECT_DIR$/perf.iml" filepath="$PROJECT_DIR$/perf.iml"/>'
                                      '</modules></component></project>')
    (repo / "perf.iml").write_text('<module type="EMPTY_MODULE" version="4"><component name="NewModuleRootManager">'
                                  '<content url="file://$MODULE_DIR$"/><orderEntry type="sourceFolder" forTests="false"/>'
                                  '</component></module>')


def install_probe(ide, plugins, work):
    classes = work / "classes"
    classes.mkdir()
    paths = [ide / "lib/*", ide / "lib/modules/*", ide / "plugins/vcs-git/lib/*"]
    subprocess.run(["javac", "-proc:none", "--release", "21", "-classpath", os.pathsep.join(map(str, paths)),
                    "-d", classes, Path(__file__).with_name("ViewportProbe.java")], check=True)
    lib = plugins / "Probe/lib"
    lib.mkdir(parents=True)
    with zipfile.ZipFile(lib / "probe.jar", "w") as jar:
        for file in classes.rglob("*.class"):
            jar.write(file, file.relative_to(classes))
        jar.writestr("META-INF/plugin.xml", """<idea-plugin><id>changelines.viewport.smoke</id>
<name>Viewport smoke test</name><version>1</version><vendor>Local test</vendor>
<depends>dev.subtlespark.changelines</depends><depends>Git4Idea</depends>
<extensions defaultExtensionNs="com.intellij"><postStartupActivity implementation="smoke.ViewportProbe"/></extensions>
</idea-plugin>""")


def verify(repo, probe, trace):
    samples = [line.split() for line in probe.splitlines() if line[0].isdigit()]
    assert len(samples) == 10, probe
    hashes = git(repo, "rev-list", "HEAD", capture_output=True, text=True).stdout.splitlines()
    rows = {sha: i for i, sha in enumerate(hashes)}
    commands = []
    for line in trace.read_text().splitlines():
        event = json.loads(line)
        args = event.get("argv", [])
        if event["event"] == "start" and "--format=@%H" in args:
            instant = datetime.datetime.fromisoformat(event["time"].replace("Z", "+00:00"))
            commands.append((instant.timestamp() * 1000, [rows[arg] for arg in args if arg in rows]))
    last = 0
    for phase, (stamp, _, start, end, visible) in enumerate(samples):
        batches = [batch for at, batch in commands if last < at <= int(stamp)]
        actual = [row for batch in batches for row in batch]
        expected = list(range(int(start), int(end) + 1)) if phase in (0, 1, 3, 4, 5, 6, 9) else []
        print(f"phase={phase} visible={visible} rows={start}..{end} commands={len(batches)} stats={actual}")
        target = (0, 900, 0, 0, 900, 900, 900, 450, 650, 650)[phase]
        assert int(start) <= target <= int(end)
        assert len(batches) == (len(expected) + 63) // 64
        assert sorted(actual) == expected and all(len(batch) <= 64 for batch in batches)
        last = int(stamp)


def run(ide, plugin, work, theme):
    repo = work / "perf-repo"
    fixture(repo)
    dirs = {key: work / key for key in ("config", "system", "plugins", "log")}
    for path in dirs.values():
        path.mkdir()
    with zipfile.ZipFile(plugin) as archive:
        archive.extractall(dirs["plugins"])
    install_probe(ide, dirs["plugins"], work)
    options = work / "idea.vmoptions"
    options.write_text((ide / "bin/idea.vmoptions").read_text() + "\n" +
                       "".join(f"-Didea.{key}.path={path}\n" for key, path in dirs.items()) +
                       "-Didea.trust.all.projects=true\n-Dide.experimental.ui.onboarding=false\n"
                       "-Djb.consents.confirmation.enabled=false\n-Didea.initially.ask.config=false\n"
                       "-Djb.privacy.policy.text=<!--999.999-->\n-Dide.no.platform.update=true\n")
    # 只延迟一次沙盒 numstat 返回，强制覆盖旧请求与手动重算的竞态。
    wrapper = work / "git-smoke"
    git_path = shutil.which("git")
    wrapper.write_text(f"""#!/bin/sh
case " $* " in
  *" --format=@%H "*)
    if [ -f .git/hold-next ]; then
      mv .git/hold-next .git/holding
      "{git_path}" "$@" > .git/held-output || exit $?
      touch .git/held
      while [ ! -f .git/release ]; do sleep 0.05; done
      cat .git/held-output
      exit 0
    fi;;
esac
exec "{git_path}" "$@"
""")
    wrapper.chmod(0o755)
    with options.open("a") as file:
        file.write(f"-Dchangelines.smoke.git={wrapper}\n")
        if theme:
            file.write(f"-Dchangelines.smoke.theme={theme}\n")
    trace = work / "git-trace.jsonl"
    env = dict(os.environ, IDEA_VM_OPTIONS=str(options), GIT_TRACE2_EVENT=str(trace))
    marker = dirs["log"] / "viewport-probe"
    with subprocess.Popen([ide / "MacOS/idea", repo], env=env) as proc:
        try:
            for _ in range(180):
                report = marker.read_text() if marker.exists() else ""
                if report.endswith("DONE\n"):
                    verify(repo, report, trace)
                    return
                if "FAIL " in report or proc.poll() is not None:
                    raise RuntimeError(report or f"IDEA exited with {proc.returncode}")
                time.sleep(1)
            raise TimeoutError("Git Log did not complete the viewport and refresh checks")
        finally:
            (repo / ".git/release").touch(exist_ok=True)
            proc.terminate()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("idea", type=Path)
    parser.add_argument("plugin_zip", type=Path)
    parser.add_argument("--theme", choices=("light", "dark"), help="Theme for this disposable sandbox")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="changelines-viewport-") as temp:
        run(args.idea.resolve() / "Contents", args.plugin_zip.resolve(), Path(temp).resolve(), args.theme)
