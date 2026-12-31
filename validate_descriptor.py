#!/usr/bin/env python3
"""Descriptor freeze validator (P2). Extracts DESCRIPTOR bytes from
Descriptor.java, checks the pinned SHA-256, and parses HID short items
to verify report layout: ID1 mouse input 40 bits, ID2 keyboard input
64 bits + output 8 bits, ID3 consumer input 16 bits, collections
balanced. Fails (exit 1) on any mismatch — build.sh runs this first.
Pattern: BlueSlate-style offline descriptor tests (MIT, ideas/pattern).
"""
import hashlib, re, sys, pathlib

PINNED = "1d903b5b0b7b87864d648b81fe9ed7f302911095d997a6235939a591973f847d"
src = pathlib.Path(__file__).parent / "src/com/priyanshu/btpad/Descriptor.java"
text = src.read_text()
m = re.search(r"DESCRIPTOR = new byte\[\]\{(.*?)\};", text, re.S)
if not m:
    sys.exit("FAIL: DESCRIPTOR not found")
body = re.sub(r"//[^\n]*", "", m.group(1))
toks = re.findall(r"\(byte\)\s*(0x[0-9A-Fa-f]+|\d+)|(0x[0-9A-Fa-f]+|\d+)", body)
data = bytes((int(a or b, 0)) & 0xFF for a, b in toks)
digest = hashlib.sha256(data).hexdigest()
if digest != PINNED:
    sys.exit(f"FAIL: descriptor hash {digest} != pinned {PINNED} "
             "(descriptor is FROZEN; a change forces host re-pair)")
if PINNED not in text:
    sys.exit("FAIL: pinned hash not present in Descriptor.java")

# Parse HID short items.
i, depth = 0, 0
report_id, size, count = 0, 0, 0
bits = {}  # (id, kind) -> bits ; kind 0x81 input, 0x91 output
while i < len(data):
    prefix = data[i]; i += 1
    if prefix == 0xFE:  # long item
        i += 2 + data[i]
        continue
    n = prefix & 0x03
    n = 4 if n == 3 else n
    val = int.from_bytes(data[i:i+n], "little") if n else 0
    i += n
    tag = prefix & 0xFC
    if tag == 0xA0: depth += 1            # Collection
    elif tag == 0xC0: depth -= 1          # End Collection
    elif tag == 0x84: report_id = val     # Report ID (0x85)
    elif tag == 0x74: size = val          # Report Size (0x75)
    elif tag == 0x94: count = val         # Report Count (0x95)
    elif tag in (0x80, 0x90):             # Input (0x81) / Output (0x91)
        bits[(report_id, prefix)] = bits.get((report_id, prefix), 0) + size * count
assert depth == 0, f"unbalanced collections depth={depth}"
expect = {(1, 0x81): 40, (2, 0x81): 64, (2, 0x91): 8, (3, 0x81): 16}
for k, v in expect.items():
    assert bits.get(k) == v, f"report {k}: {bits.get(k)} bits != {v}"
print(f"descriptor OK: {len(data)} bytes sha256={digest[:16]}… "
      f"mouse 5B / keyboard 8B+LED / consumer 2B")
