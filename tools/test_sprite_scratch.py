#!/usr/bin/env python3
"""Check animated sprites drawn through the scratch (SpriteScratch.java) against sprites drawn straight into the atlas, without a game."""
import os
from pathlib import Path
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parent.parent
    env = dict(os.environ)
    java_home = Path(env.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "25"], text=True, capture_output=True, check=True).stdout.strip())
    env["JAVA_HOME"] = str(java_home)
    with tempfile.TemporaryDirectory(prefix="pm-sprites-") as directory:
        temp = Path(directory)
        init = temp / "classpath.gradle"
        init.write_text("""rootProject {
    afterEvaluate {
        tasks.register('pmSpriteClasspath') {
            dependsOn tasks.named('classes')
            doLast { println 'PM_SPRITE_CP=' + (sourceSets.main.output + configurations.compileClasspath).asPath }
        }
    }
}
""")
        result = subprocess.run(
            [str(root / "gradlew"), *([] if env.get("CI") else ["--offline"]), "-q", "-I", str(init), ":pmSpriteClasspath"],
            cwd=root, env=env, text=True, stdout=subprocess.PIPE, check=True,
        )
        cp = next(line.partition("PM_SPRITE_CP=")[2] for line in result.stdout.splitlines() if "PM_SPRITE_CP=" in line)
        # LWJGL's natives are only on the runtime classpath, which needs the launcher's libraries too. Gradle caches them next to its jars.
        natives = [str(n) for p in cp.split(os.pathsep) if "/org.lwjgl/" in p for n in Path(p).parents[2].glob("*/*/*-natives-macos-arm64.jar")]
        cp = os.pathsep.join(dict.fromkeys([*cp.split(os.pathsep), *natives]))
        library = next(p for p in (Path(entry) / "natives/libpuremetal.dylib" for entry in cp.split(os.pathsep)) if p.is_file())
        compiled = temp / "classes"
        subprocess.run([str(java_home / "bin/javac"), "-d", str(compiled), "-cp", cp,
                        str(root / "tools/TestSpriteScratch.java"), str(root / "tools/TestSpriteScratchPass.java")], check=True)
        java = [str(java_home / "bin/java"), "--enable-native-access=ALL-UNNAMED", "-Djava.io.tmpdir=" + str(temp),
                "-cp", str(compiled) + os.pathsep + cp]
        package = "io.github.imcinq.puremetal.backend."
        subprocess.run([*java, package + "TestSpriteScratch"], cwd=temp, check=True)
        atlases = []
        for used in (False, True):
            out = temp / f"atlas-{int(used)}.bin"
            subprocess.run([*java, package + "TestSpriteScratchPass", str(library), str(out), str(used).lower()], cwd=temp, check=True,
                           env={**env, "PUREMETAL_SPRITE_SCRATCH": str(int(used))})
            atlases.append(out.read_bytes())
        if atlases[0] != atlases[1]:
            raise SystemExit("FAIL: the atlas differs when sprites go through the scratch")
        print("PASS the atlas is the same with and without the sprite scratch")


if __name__ == "__main__":
    main()
