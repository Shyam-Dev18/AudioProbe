#!/usr/bin/env python3
"""Collect non-root ADB audio diagnostics into per-device JSON and raw files."""

from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


COMMANDS = {
    "getprop": ["shell", "getprop"],
    "kernel": ["shell", "cat", "/proc/version"],
    "audio_flinger": ["shell", "dumpsys", "media.audio_flinger"],
    "audio_policy": ["shell", "dumpsys", "media.audio_policy"],
    "camera": ["shell", "dumpsys", "media.camera"],
}


def run_command(command: list[str], timeout: int = 90) -> tuple[str, int]:
    try:
        result = subprocess.run(
            command,
            check=False,
            capture_output=True,
            text=True,
            timeout=timeout,
            encoding="utf-8",
            errors="replace",
        )
    except subprocess.TimeoutExpired as error:
        stdout = error.stdout.decode(errors="replace") if isinstance(error.stdout, bytes) else error.stdout or ""
        stderr = error.stderr.decode(errors="replace") if isinstance(error.stderr, bytes) else error.stderr or ""
        return f"{stdout}{stderr}\nCommand timed out after {timeout} seconds.\n", 124
    except OSError as error:
        return f"Command could not be executed: {error}\n", 127
    output = result.stdout
    if result.stderr:
        output += ("\n" if output and not output.endswith("\n") else "") + result.stderr
    return output, result.returncode


def parse_properties(text: str) -> dict[str, str]:
    properties: dict[str, str] = {}
    for line in text.splitlines():
        match = re.match(r"\[([^\]]+)]\s*:\s*\[(.*)]$", line.strip())
        if match:
            properties[match.group(1)] = match.group(2)
    return properties


def parse_logical_input_routes(text: str) -> list[dict[str, Any]]:
    routes: dict[tuple[str, str], dict[str, Any]] = {}
    active: dict[str, Any] | None = None
    pending: dict[str, Any] | None = None
    recent_port_id: int | None = None
    for line in text.splitlines():
        if re.match(r"\s*Device \d+:", line):
            active = None
            pending = None
        modern = re.search(
            r'Port ID:\s*(\d+);\s*"([^"]+)";\s*\{(AUDIO_DEVICE_IN_[A-Z0-9_]+),\s*@:?([^}]*)}',
            line,
        )
        legacy = re.search(r"tag name:\s*(Built-In.*)$", line)
        port_id_match = re.search(r"- id:\s*(\d+)", line)
        if port_id_match:
            recent_port_id = int(port_id_match.group(1))
        if modern:
            label = modern.group(2).strip()
            device_type = modern.group(3)
            address = modern.group(4).strip() or "Not reported"
            key = (device_type, address)
            active = routes.setdefault(
                key,
                {
                    "port_id": int(modern.group(1)),
                    "label": label,
                    "type": device_type,
                    "address": address,
                    "sample_rates_hz": [],
                    "channel_masks": [],
                },
            )
            continue
        if "tag name:" in line:
            active = None
            pending = None
            if legacy:
                label = legacy.group(1).strip()
                pending = {
                    "port_id": recent_port_id,
                    "label": label,
                    "type": None,
                    "address": "Not reported",
                    "sample_rates_hz": [],
                    "channel_masks": [],
                }
            continue
        if pending is not None:
            if port_id_match:
                pending["port_id"] = int(port_id_match.group(1))
            type_match = re.search(r"- type:\s*(AUDIO_DEVICE_IN_[A-Z0-9_]+)", line)
            if type_match:
                pending["type"] = type_match.group(1)
                key = (pending["type"], pending["label"])
                active = routes.setdefault(key, pending)
                pending = None
            elif "- type:" in line:
                pending = None
        if active is None:
            continue
        address_match = re.search(r"- address:\s*(.*)$", line)
        if address_match and active["address"] == "Not reported":
            active["address"] = address_match.group(1).strip() or "Not reported"
        rate_match = re.search(r"sampling rates:\s*([0-9, ]+)", line)
        if rate_match:
            active["sample_rates_hz"] = sorted(
                set(active["sample_rates_hz"])
                | {int(rate.strip()) for rate in rate_match.group(1).split(",") if rate.strip()}
            )
        mask_match = re.search(r"channel masks:\s*([0-9xXa-fA-F, ]+)", line)
        if mask_match:
            masks = [mask.strip() for mask in mask_match.group(1).split(",") if mask.strip()]
            active["channel_masks"] = sorted(set(active["channel_masks"]) | set(masks))
    return list(routes.values())


def parse_audio_policy(text: str) -> dict[str, Any]:
    available = re.search(r"Available input devices(?: \(\d+\))?:", text)
    input_section = text[available.end():] if available else ""
    section_end = re.search(
        r"(?m)^\s*(?:HW Modules dump:|Hardware modules \(|HW Module \d+:|Input MixPorts \()",
        input_section,
    )
    if section_end:
        input_section = input_section[:section_end.start()]
    all_routes = parse_logical_input_routes(input_section)
    routes = [
        route for route in all_routes
        if route["type"] in {"AUDIO_DEVICE_IN_BUILTIN_MIC", "AUDIO_DEVICE_IN_BACK_MIC"}
    ]
    return {
        "logical_builtin_input_routes": routes,
        "logical_builtin_input_route_count": len(routes),
        "other_logical_input_routes": [route for route in all_routes if route not in routes],
        "physical_microphone_count": None,
        "physical_microphone_count_note": "ADB audio-policy routes do not establish physical microphone count.",
        "input_mix_profiles": [
            {
                "label": route["label"],
                "sample_rates_hz": route["sample_rates_hz"],
                "channel_masks": route["channel_masks"],
            }
            for route in routes
        ],
        "stereo_independence_demonstrated": False,
    }


def device_serials(adb: str) -> tuple[str, list[tuple[str, str]], int]:
    output, status = run_command([adb, "devices", "-l"], timeout=20)
    devices: list[tuple[str, str]] = []
    for line in output.splitlines()[1:]:
        fields = line.split()
        if len(fields) >= 2:
            devices.append((fields[0], fields[1]))
    return output, devices, status


def collect_device(adb: str, serial: str, output_dir: Path, device_list: str) -> Path:
    device_dir = output_dir / safe_name(serial)
    raw_dir = device_dir / "raw"
    raw_dir.mkdir(parents=True, exist_ok=True)
    raw_outputs: dict[str, dict[str, Any]] = {
        "adb_devices": {"output": device_list, "exit_code": 0},
    }
    (raw_dir / "adb_devices.txt").write_text(device_list, encoding="utf-8")
    for name, args in COMMANDS.items():
        output, status = run_command([adb, "-s", serial, *args])
        raw_outputs[name] = {"output": output, "exit_code": status}
        (raw_dir / f"{name}.txt").write_text(output, encoding="utf-8")

    properties = parse_properties(raw_outputs["getprop"]["output"])
    kernel_output = raw_outputs["kernel"]["output"].strip()
    policy = parse_audio_policy(raw_outputs["audio_policy"]["output"])
    report = {
        "device": {
            "serial": serial,
            "manufacturer": properties.get("ro.product.manufacturer"),
            "brand": properties.get("ro.product.brand"),
            "model": properties.get("ro.product.model"),
            "device": properties.get("ro.product.device"),
            "android_version": properties.get("ro.build.version.release"),
            "sdk": int_or_none(properties.get("ro.build.version.sdk")),
            "build_id": properties.get("ro.build.id"),
            "build_fingerprint": properties.get("ro.build.fingerprint"),
            "kernel": kernel_output or None,
        },
        "microphones": {
            "reported_count": None,
            "details": [],
            "physical_positions_known": False,
            "note": "Non-root ADB does not expose complete MicrophoneInfo physical metadata.",
        },
        "audio_inputs": policy,
        "audio_outputs": {"devices_reported": parse_output_routes(raw_outputs["audio_policy"]["output"])},
        "audio_effects": parse_effect_descriptors(
            raw_outputs["audio_flinger"]["output"],
            raw_outputs["audio_policy"]["output"],
        ),
        "recording_tests": [],
        "channel_analysis": {
            "correlation": None,
            "relative_delay_us": None,
            "independence_status": "UNKNOWN; no app-level acoustic capture was performed by this script.",
        },
        "gcc_phat": {"tested": False, "results": []},
        "physical_testing": {"completed": False, "results": []},
        "feasibility": {
            "classification": "CONDITIONAL",
            "reason": "ADB inspection only; physical validation pending.",
            "physical_validation": "PHYSICAL VALIDATION PENDING",
        },
        "raw_command_status": {
            name: result["exit_code"] for name, result in raw_outputs.items()
        },
        "generated_at": datetime.now(timezone.utc).isoformat(),
    }
    report_path = device_dir / f"{safe_name(serial)}_audio_report.json"
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    (raw_dir / "all_raw_outputs.json").write_text(
        json.dumps(raw_outputs, indent=2, ensure_ascii=False),
        encoding="utf-8",
    )
    return report_path


def parse_output_routes(text: str) -> list[dict[str, Any]]:
    routes: dict[tuple[str, str], dict[str, Any]] = {}
    active: dict[str, Any] | None = None
    pending: dict[str, Any] | None = None
    recent_port_id: str | None = None
    for line in text.splitlines():
        match = re.search(
            r'Port ID:\s*(\d+);\s*"([^"]+)";\s*\{(AUDIO_DEVICE_OUT_[A-Z0-9_]+),\s*@:?([^}]*)}',
            line,
        )
        if match:
            active = {
                "port_id": match.group(1),
                "label": match.group(2),
                "type": match.group(3),
                "address": match.group(4).strip() or "Not reported",
                "sample_rates_hz": [],
                "channel_masks": [],
            }
            routes[(active["type"], active["label"])] = active
            continue
        if re.match(r"\s*Device \d+:", line):
            active = None
            pending = None
        id_match = re.search(r"- id:\s*(\d+)", line)
        if id_match:
            recent_port_id = id_match.group(1)
        label_match = re.search(r"tag name:\s*(.+)$", line)
        if label_match:
            active = None
            pending = {
                "port_id": recent_port_id or "",
                "label": label_match.group(1).strip(),
                "type": None,
                "address": "Not reported",
                "sample_rates_hz": [],
                "channel_masks": [],
            }
            continue
        if pending is not None:
            type_match = re.search(r"- type:\s*(AUDIO_DEVICE_OUT_[A-Z0-9_]+)", line)
            if type_match:
                pending["type"] = type_match.group(1)
                active = pending
                routes[(active["type"], active["label"])] = active
                pending = None
            elif "- type:" in line:
                pending = None
        if active is None:
            continue
        address_match = re.search(r"- address:\s*(.*)$", line)
        if address_match:
            active["address"] = address_match.group(1).strip() or "Not reported"
        rates = re.search(r"sampling rates:\s*([0-9, ]+)", line)
        if rates:
            active["sample_rates_hz"] = sorted(
                set(active["sample_rates_hz"])
                | {int(value.strip()) for value in rates.group(1).split(",") if value.strip()}
            )
        masks = re.search(r"channel masks:\s*([0-9xXa-fA-F, ]+)", line)
        if masks:
            active["channel_masks"] = sorted(
                set(active["channel_masks"])
                | {value.strip() for value in masks.group(1).split(",") if value.strip()}
            )
    return list(routes.values())


def parse_effect_descriptors(text: str, policy_text: str = "") -> list[str]:
    effects = []
    for line in text.splitlines():
        match = re.search(
            r"^\s*(?:-\s*)?(Noise Suppression|Acoustic Echo Canceler|Automatic Gain Control)\b",
            line,
        )
        if match:
            effects.append(match.group(1))
    dolby = re.search(r"(?m)^\s*-\s*name:\s*DAP\s*$", text)
    if dolby:
        implementor = re.search(r"(?m)^\s*-\s*implementor:\s*(.+)$", text[dolby.end():])
        state = re.search(
            r'Music Effect\?\s*(yes|no);\s*"DAP";\s*(Enabled|Disabled);\s*(Active|Idle)',
            policy_text,
            re.IGNORECASE,
        )
        name = f"Dolby DAP ({implementor.group(1).strip()})" if implementor else "Dolby DAP"
        if state:
            effects.append(
                f"{name}: {'enabled' if state.group(2).lower() == 'enabled' else 'disabled'}, "
                f"{state.group(3).lower()} (audio_policy reported)",
            )
        else:
            effects.append(f"{name}: descriptor reported; active state unknown")
    return sorted(set(effects))


def int_or_none(value: str | None) -> int | None:
    try:
        return int(value) if value is not None else None
    except ValueError:
        return None


def safe_name(value: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]+", "_", value).strip("_.") or "device"


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="Collect only the specified connected ADB serial.")
    parser.add_argument("--output", type=Path, default=Path("reports/"), help="Output directory (default: reports/).")
    parser.add_argument("--adb", default="adb", help="ADB executable (default: adb from PATH).")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    adb = shutil.which(args.adb)
    if adb is None:
        print(f"ADB executable not found: {args.adb}", file=sys.stderr)
        return 2
    device_list, devices, status = device_serials(adb)
    (args.output / "adb_devices.txt").parent.mkdir(parents=True, exist_ok=True)
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "adb_devices.txt").write_text(device_list, encoding="utf-8")
    if status != 0:
        print(f"adb devices failed with status {status}", file=sys.stderr)
        return status or 2
    ready = [serial for serial, state in devices if state == "device"]
    if args.serial:
        if args.serial not in ready:
            print(f"Requested device is not connected and ready: {args.serial}", file=sys.stderr)
            return 3
        ready = [args.serial]
    if not ready:
        print("No connected, authorized ADB devices found.", file=sys.stderr)
        return 4
    for serial in ready:
        report_path = collect_device(adb, serial, args.output, device_list)
        print(f"Saved diagnostics for {serial}: {report_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
