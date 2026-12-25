"""Prints TvSettings.restartCommand for the package given, as the app would send it to a box."""
import re, sys
s = open("app/src/main/java/dev/nuvioremote/watch/TvSettings.kt", encoding="utf-8").read()
body = s[s.index("fun restartCommand"):s.index("enum class Type")]
parts = re.findall(r'"((?:[^"\\]|\\.)*)"', re.sub(r"^\s*//.*$", "", body, flags=re.M))
print("".join(parts).replace("$pkg", sys.argv[1]).replace('\\"', '"').replace("\\$", "$"))
