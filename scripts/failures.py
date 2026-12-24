#!/usr/bin/env python3
"""Prints failed tests from JUnit XML reports. Usage: failures.py DIR..."""
import sys, pathlib, xml.etree.ElementTree as ET
total = failed = 0
for d in sys.argv[1:]:
    for f in pathlib.Path(d).rglob("TEST-*.xml"):
        for c in ET.parse(f).getroot().iter("testcase"):
            total += 1
            for x in list(c.findall("failure")) + list(c.findall("error")):
                failed += 1
                lines = (x.text or "").splitlines()
                own = [l.strip() for l in lines if "chuikanri" in l][:3]
                print(f"FAIL {c.get('classname')} > {c.get('name')}\n     {(x.get('message') or lines[0] if lines else '')[:400]}\n     " + "\n     ".join(own))
print(f"{total} tests, {failed} failed")
sys.exit(1 if failed else 0)
