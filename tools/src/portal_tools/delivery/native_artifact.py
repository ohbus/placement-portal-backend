"""Verify compiled GraalVM native executable binary format and architecture."""

from __future__ import annotations

import argparse
import os
import struct
from collections.abc import Sequence
from pathlib import Path

from portal_tools.delivery._common import fail

ELF_MAGIC = b"\x7fELF"
MACHO_64_LE = b"\xcf\xfa\xed\xfe"
MACHO_64_BE = b"\xfe\xed\xfa\xcf"
MACHO_32_LE = b"\xce\xfa\xed\xfe"
MACHO_32_BE = b"\xfe\xed\xfa\xce"
MACHO_FAT_BE = b"\xca\xfe\xba\xbe"

ELF_MACHINES: dict[int, str] = {
    0x3E: "amd64",
    0xB7: "arm64",
}

MACHO_CPUTYPES: dict[int, str] = {
    0x01000007: "amd64",
    0x0100000C: "arm64",
}

SUPPORTED_ARCHES = ("amd64", "arm64")


def _has_elf_interp(data: bytes, endian: str, ei_class: int) -> bool:
    if ei_class == 2 and len(data) >= 58:
        e_phoff = struct.unpack(f"{endian}Q", data[32:40])[0]
        e_phentsize, e_phnum = struct.unpack(f"{endian}HH", data[54:58])
    elif ei_class == 1 and len(data) >= 46:
        e_phoff = struct.unpack(f"{endian}I", data[28:32])[0]
        e_phentsize, e_phnum = struct.unpack(f"{endian}HH", data[42:46])
    else:
        return False

    if e_phentsize < 4 or e_phoff == 0:
        return False
    for idx in range(e_phnum):
        offset = e_phoff + idx * e_phentsize
        if offset + 4 > len(data):
            break
        p_type = struct.unpack(f"{endian}I", data[offset : offset + 4])[0]
        if p_type == 3:  # PT_INTERP
            return True
    return False


def inspect_native_binary(data: bytes) -> tuple[bool, str]:
    """Return (is_executable, detected_arch) by parsing ELF or Mach-O headers."""
    if data.startswith(ELF_MAGIC) and len(data) >= 20:
        ei_class = data[4]
        ei_data = data[5]
        if ei_data not in (1, 2) or ei_class not in (1, 2):
            return False, "unknown"
        endian = "<" if ei_data == 1 else ">"
        e_type, e_machine = struct.unpack(f"{endian}HH", data[16:20])
        is_exec = e_type == 2 or (e_type == 3 and _has_elf_interp(data, endian, ei_class))
        return is_exec, ELF_MACHINES.get(e_machine, "unknown")

    magic = data[:4]
    if magic in (MACHO_64_LE, MACHO_64_BE, MACHO_32_LE, MACHO_32_BE) and len(data) >= 16:
        endian = "<" if magic in (MACHO_64_LE, MACHO_32_LE) else ">"
        cputype, _cpusubtype, filetype = struct.unpack(f"{endian}III", data[4:16])
        return filetype == 2, MACHO_CPUTYPES.get(cputype, "unknown")

    if magic == MACHO_FAT_BE and len(data) >= 8:
        nfat_arch = struct.unpack(">I", data[4:8])[0]
        if 1 <= nfat_arch <= 16 and len(data) >= 8 + nfat_arch * 20:
            arches: set[str] = set()
            all_exec = True
            for idx in range(nfat_arch):
                entry = data[8 + idx * 20 : 8 + (idx + 1) * 20]
                cputype, _cpusubtype, offset, size, _align = struct.unpack(">IIIII", entry)
                if offset + 16 <= len(data) and size >= 16:
                    slice_exec, slice_arch = inspect_native_binary(data[offset : offset + size])
                    if not slice_exec:
                        all_exec = False
                    arches.add(slice_arch)
                else:
                    arches.add(MACHO_CPUTYPES.get(cputype, "unknown"))
            detected = next(iter(arches)) if len(arches) == 1 else ",".join(sorted(arches))
            return all_exec, detected

    return False, "unknown"


def verify_native_artifact(service: str, artifact: Path, expected_arch: str = "") -> None:
    """Verify that `artifact` is an executable native binary matching `expected_arch`."""
    if not service:
        fail("service name is required")
    if not artifact.is_file() or not os.access(artifact, os.X_OK):
        fail(f"native artifact is missing or not executable: {service} ({artifact})")

    data = artifact.read_bytes()
    is_exec, detected_arch = inspect_native_binary(data)
    if not is_exec:
        fail(f"native artifact is not an executable: {service} (arch={detected_arch})")

    if expected_arch:
        if expected_arch not in SUPPORTED_ARCHES:
            fail(f"unsupported expected architecture: {expected_arch}", code=2)
        if expected_arch not in detected_arch.split(","):
            fail(
                f"native artifact architecture mismatch: expected {expected_arch} "
                f"(got {detected_arch})"
            )

    print(f"native executable verified: {service} ({artifact})")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-native-artifact.sh <service> <artifact> [arch]`."""
    parser = argparse.ArgumentParser(description="Verify native executable format and architecture.")
    parser.add_argument("service", help="Service name.")
    parser.add_argument("artifact", type=Path, help="Path to native executable.")
    parser.add_argument("expected_arch", nargs="?", default="", help="Optional target arch.")
    args = parser.parse_args(argv)

    verify_native_artifact(args.service, args.artifact, args.expected_arch)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
