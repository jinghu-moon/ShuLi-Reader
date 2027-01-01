"""Compare file windows and bounded SQLite BLOBs without installing the app."""
import os
from pathlib import Path
import subprocess
import tempfile
import uuid


def run(*args):
    subprocess.run(args, check=True)


def main():
    sdk = Path(os.environ["ANDROID_HOME"])
    android = sdk / "platforms/android-36/android.jar"
    d8 = sdk / "build-tools/36.0.0/lib/d8.jar"
    source = Path(__file__).with_name("StorageProbe.java")
    with tempfile.TemporaryDirectory() as tmp:
        jar = Path(tmp) / "probe.jar"
        run("javac", "--release", "8", "-cp", android, "-d", tmp, source)
        run("java", "-cp", d8, "com.android.tools.r8.D8", "--min-api", "24", "--lib",
            android, "--output", jar, Path(tmp) / "StorageProbe.class")
        remote = "/data/local/tmp/shuli-" + uuid.uuid4().hex
        run("adb", "shell", "mkdir", remote)
        try:
            run("adb", "push", jar, remote + "/probe.jar")
            run("adb", "shell", "chmod", "444", remote + "/probe.jar")
            run("adb", "shell", "CLASSPATH=" + remote + "/probe.jar",
                "app_process", "/system/bin", "StorageProbe", remote)
        finally:
            run("adb", "shell", "rm", "-f", remote + "/probe.jar")
            run("adb", "shell", "rmdir", remote)


if __name__ == "__main__":
    main()
