#!/usr/bin/env python3
"""Check the Texture Animations setting on Minecraft's own TextureAtlas, without starting a game or opening a window."""
import os
from pathlib import Path
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parent.parent
    env = dict(os.environ)
    java_home = Path(env.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "25"], text=True, capture_output=True, check=True).stdout.strip())
    env["JAVA_HOME"] = str(java_home)
    with tempfile.TemporaryDirectory(prefix="pm-animations-") as directory:
        temp = Path(directory).resolve()
        init = temp / "classpath.gradle"
        init.write_text("""rootProject {
    afterEvaluate {
        tasks.register('pmAnimationClasspath') {
            dependsOn tasks.named('classes')
            doLast { println 'PM_ANIMATION_CP=' + (sourceSets.main.output + configurations.compileClasspath).asPath }
        }
    }
}
""")
        result = subprocess.run(
            [str(root / "gradlew"), *([] if env.get("CI") else ["--offline"]), "-q", "-I", str(init), ":pmAnimationClasspath"],
            cwd=root, env=env, text=True, stdout=subprocess.PIPE, check=True,
        )
        cp = next(line.partition("PM_ANIMATION_CP=")[2] for line in result.stdout.splitlines() if "PM_ANIMATION_CP=" in line)
        cp = os.pathsep.join(p for p in cp.split(os.pathsep) if "/maven.modrinth/sodium/" not in p)
        compiled = temp / "classes"
        subprocess.run([str(java_home / "bin/javac"), "-nowarn", "-d", str(compiled), "-cp", cp,
                        str(root / "tools/TestTextureAnimations.java")], check=True)
        groups = os.pathsep.join(str(root / p) for p in ["build/classes/java/main", "build/resources/main"])
        for saved_off in (False, True):
            game = temp / ("saved-off" if saved_off else "default")
            (game / "config").mkdir(parents=True)
            if saved_off:
                (game / "config/puremetal.properties").write_text("textureAnimations=false\nrenderScale=75\n")
            subprocess.run([str(java_home / "bin/java"), "-Djava.awt.headless=true", "-Dfabric.development=true",
                            "-Dfabric.defaultModDistributionNamespace=official", "-Dfabric.defaultMixinRemapType=static",
                            "-Dfabric.classPathGroups=" + groups, "-cp", str(compiled) + os.pathsep + cp,
                            "TestTextureAnimations", str(game)], cwd=game, check=True)


if __name__ == "__main__":
    main()
