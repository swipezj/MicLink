"""Require a real loopback test even when the Gradle task could skip it."""
import pathlib
import xml.etree.ElementTree as ET

path = pathlib.Path(__file__).resolve().parents[1] / "android/app/build/test-results/testDebugUnitTest"
cases = [case for result in path.glob("TEST-*.xml") for case in ET.parse(result).iter("testcase")]
if not any(case.get("classname") == "dev.miclink.LinkTest" and
           case.get("name") == "receiverInterop" for case in cases):
    raise SystemExit("Missing Kotlin/Rust loopback test")
for case in cases:
    if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
        raise SystemExit(f"Test did not pass: {case.get('name')}")
print(f"{len(cases)} JVM tests passed, including receiverInterop")
