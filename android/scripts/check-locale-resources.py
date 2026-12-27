#!/usr/bin/env python3
"""Fail a build on missing, extra or format-incompatible app-owned locale copy."""
from collections import Counter
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
FOLDERS = (
    ROOT / "clientCore/src/main/res",
    ROOT / "taskifyPersonal/src/main/res",
    ROOT / "taskifyPersonal/src/fixture/res",
)
FORMATS = re.compile(r"%([1-9]\d*\$[ds])")
ANDROID = "{http://schemas.android.com/apk/res/android}"

def read(path, language):
    resources = ET.parse(path).getroot()
    entries = {}
    for entry in resources:
        key = (entry.tag, entry.attrib["name"])
        assert key not in entries, (path, key)
        if entry.tag == "string":
            entries[key] = {"text": "".join(entry.itertext())}
        elif entry.tag == "plurals":
            values = {item.attrib["quantity"]: "".join(item.itertext()) for item in entry}
            # CLDR integer categories: Spanish/French include many at
            # million-scale quantities. English is one/other.
            required = {"one", "other"} if language == "en" else {"one", "other", "many"}
            assert len(values) == len(entry) and set(values) == required, (path, key)
            entries[key] = values
        else:
            raise AssertionError((path, key))
    return entries

def formats(text):
    # These resources use indexed strings/integers only. Literal percent signs
    # must be escaped rather than silently interpreted as extra arguments.
    stripped = FORMATS.sub("", text).replace("%%", "")
    assert "%" not in stripped, text
    return Counter(FORMATS.findall(text))

total = 0
for folder in FOLDERS:
    source = folder / "values/strings.xml"
    baseline = read(source, "es")
    spanish = folder / "values-es/strings.xml"
    assert source.read_bytes() == spanish.read_bytes(), (source, spanish)
    for language in ("es", "en", "fr"):
        translated = read(folder / f"values-{language}/strings.xml", language)
        assert set(translated) == set(baseline), (folder, language, set(baseline) ^ set(translated))
        for key, values in baseline.items():
            for quantity, actual in translated[key].items():
                text = values[quantity]
                assert actual.strip(), (folder, language, key, quantity)
                assert formats(actual) == formats(text), (folder, language, key, quantity)
        total += len(translated)
app = ROOT / "taskifyPersonal"
manifest = ET.parse(app / "src/main/AndroidManifest.xml").getroot()
assert ANDROID + "localeConfig" not in manifest.find("application").attrib
assert not (app / "src/main/res/xml/task0s_locales.xml").exists()
assert (app / "src/main/res/resources.properties").read_text().strip() == "unqualifiedResLocale=es"
build = (app / "build.gradle.kts").read_text()
assert re.search(r'androidResources \{\s*generateLocaleConfig = true\s*localeFilters \+= listOf\("es", "en", "fr"\)\s*\}', build)
assert "resourceConfigurations" not in build
print(f"Validated {total} locale resource entries, Spanish base equivalence and exact AGP locale generation settings.")
