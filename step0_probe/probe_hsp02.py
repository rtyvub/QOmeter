#!/usr/bin/env python3
"""Windows BLE Step 0 verification probe for the Qubo 10A Smart Plug (HSP02).

Uses bleak (WinRT) + cryptography based on BLE protocol findings from
scharanruka/qubo10a-plug-local-control.

Subcommands:
  scan       Discover nearby QBO_P_* BLE plugs (or --all BLE devices).
  inspect    Unauthenticated read-only GATT dump + dd01..dd04 snapshot.
  poll       Poll dd04/dd02/dd03 at a fixed interval (with glitch filtering).
  provision  Write custom 16-byte securityKey + 2.4 GHz Wi-Fi over ee01 (needs S_01).
  relay      Send AES-128-ECB relay ON/OFF frame to dd02 and confirm state.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
import time
import uuid as uuidlib
from dataclasses import dataclass
from typing import Optional

from bleak import BleakClient, BleakError, BleakScanner
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

SERVICE_DD = "000000dd-0000-1000-8000-00805f9b34fb"
DD01 = "0000dd01-0000-1000-8000-00805f9b34fb"  # model / hardware / firmware
DD02 = "0000dd02-0000-1000-8000-00805f9b34fb"  # relay state (read) + command (write)
DD03 = "0000dd03-0000-1000-8000-00805f9b34fb"  # vendor status: S_01, S_06, E_05
DD04 = "0000dd04-0000-1000-8000-00805f9b34fb"  # live telemetry CSV or "0" when off
EE01 = "0000ee01-0000-1000-8000-00805f9b34fb"  # provisioning channel (write-only)

KDF_KEY = "NdRgUkXp2s5vByAD"
SPID = "d10e4bfb0153496e8e8bb955f7ebe413"
DEFAULT_KEY = "ABCDEFGHIJKLMNOP"

# Per-field sanity bounds for dd04 voltage glitch filtering
V_MIN, V_MAX = 80.0, 300.0
P_MIN, P_MAX = 0.0, 4000.0
VOLT_CARRY_S = 60.0


def ts() -> str:
    return time.strftime("%H:%M:%S")


def pad_to_16(raw: bytes) -> bytes:
    rem = len(raw) % 16
    return raw if rem == 0 else raw + b" " * (16 - rem)


def aes_ecb_encrypt_hex(key_utf8: str, plaintext: bytes) -> str:
    key_bytes = pad_to_16(key_utf8.encode("utf-8"))
    if len(key_bytes) != 16:
        raise ValueError(f"AES-128 key must be <=16 bytes UTF-8, got {len(key_utf8.encode('utf-8'))}")
    encryptor = Cipher(algorithms.AES(key_bytes), modes.ECB()).encryptor()
    cipher = encryptor.update(pad_to_16(plaintext)) + encryptor.finalize()
    return cipher.hex()


def build_provision_frame(ssid: str, password: str, security_key: str) -> bytes:
    """Build ee01 commissioning frame matching reference/provision.py."""
    sk_hex = aes_ecb_encrypt_hex(KDF_KEY, security_key.encode("utf-8"))
    u = lambda: str(uuidlib.uuid4())
    payload = {
        "sk": sk_hex,
        "a": 1,
        "s": ssid,
        "p": password,
        "lduid": u(),
        "guid": u(),
        "duid": u(),
        "euid": u(),
        "spid": SPID,
        "uuid": u(),
        "murl": "mqtt.platform.quboworld.com:8883",
        "hurl": "srvc.platform.quboworld.com:443",
        "ourl": "",
        "ota-token": "",
        "atok": "",
        "rtok": "",
        "rc": 0,
    }
    return json.dumps(payload, separators=(",", ":")).encode("utf-8")


def build_relay_frame(power: str, security_key: str) -> bytes:
    """Build dd02 AES-128-ECB relay command matching reference/qubo_poller.py."""
    cmd = {
        "command": {
            "devices": {
                "services": {
                    "lcSwitchControl": {
                        "instanceId": 0,
                        "attributes": {"power": power},
                    }
                }
            }
        }
    }
    plain = json.dumps(cmd, separators=(",", ":")).encode("utf-8")
    cipher_hex = aes_ecb_encrypt_hex(security_key, plain)
    return json.dumps({"data": cipher_hex}, separators=(",", ":")).encode("utf-8")


@dataclass
class VoltageCarryFilter:
    last_good_v: Optional[float] = None
    bad_since: Optional[float] = None

    def filter(self, volts: float, now: float) -> Optional[float]:
        if V_MIN <= volts <= V_MAX:
            self.last_good_v = volts
            self.bad_since = None
            return volts
        if self.bad_since is None:
            self.bad_since = now
        if self.last_good_v is not None and (now - self.bad_since) < VOLT_CARRY_S:
            return self.last_good_v
        return None


def parse_dd04(raw_str: str, v_filter: VoltageCarryFilter, now: float) -> Optional[dict]:
    """Parse dd04 CSV ('mA,V,W,f4,f5') or bare '0' when relay is OFF."""
    stripped = raw_str.strip()
    if stripped == "0":
        return {
            "relay_active_telemetry": False,
            "current_a": 0.0,
            "voltage_v": 0.0,
            "watts": 0.0,
            "f4": "0",
            "f5": "0",
            "raw": stripped,
        }
    parts = stripped.split(",")
    if len(parts) != 5:
        return None
    try:
        current_ma = float(parts[0])
        volts_raw = float(parts[1])
        watts = float(parts[2])
    except ValueError:
        return None
    if not (P_MIN <= watts <= P_MAX):
        return None

    filtered_v = v_filter.filter(volts_raw, now)
    return {
        "relay_active_telemetry": True,
        "current_a": round(current_ma / 1000.0, 3),
        "voltage_v": filtered_v,
        "voltage_raw": volts_raw,
        "watts": watts,
        "f4": parts[3],
        "f5": parts[4],
        "raw": stripped,
    }


async def ensure_unbonded(address: str) -> None:
    """Clear any stale Windows OS BLE bond."""
    try:
        from winrt.windows.devices.bluetooth import BluetoothLEDevice

        addr_int = int(address.replace(":", ""), 16)
        le_dev = await BluetoothLEDevice.from_bluetooth_address_async(addr_int)
        if le_dev is not None and le_dev.device_information.pairing.is_paired:
            res = await le_dev.device_information.pairing.unpair_async()
            print(f"[{ts()}] Cleared stale Windows BLE bond for {address} (status={res.status})")
    except Exception:
        pass


async def find_plug(address: Optional[str], timeout: float = 10.0):
    """Discover target BLEDevice fresh so WinRT caches a clean handle."""
    if address:
        target = address.upper()
        await ensure_unbonded(target)
        dev = await BleakScanner.find_device_by_address(target, timeout=timeout)
        if dev is None:
            raise RuntimeError(
                f"Plug {target} not found in {timeout:.0f}s scan. "
                "Verify it is powered on, in range, and not bonded in Windows Settings."
            )
        return dev

    discovered = await BleakScanner.discover(timeout=timeout, return_adv=True)
    matches = [
        (d, adv)
        for d, adv in discovered.values()
        if "QBO_P_" in (d.name or adv.local_name or "")
        or "QUBO_P_" in (d.name or adv.local_name or "")
    ]
    if not matches:
        raise RuntimeError(
            "No QBO_P_* / QUBO_P_* device found. Run `scan --all` to inspect all nearby BLE devices."
        )
    if len(matches) > 1:
        names = ", ".join(f"{d.name} ({d.address})" for d, _ in matches)
        raise RuntimeError(f"Multiple Qubo plug devices found ({names}); pass --address.")
    await ensure_unbonded(matches[0][0].address)
    return matches[0][0]


async def read_ascii(client: BleakClient, char_uuid: str) -> str:
    data = await client.read_gatt_char(char_uuid)
    return bytes(data).decode("ascii", "replace")


async def write_chunked(client: BleakClient, char_uuid: str, data: bytes, chunk: int = 20) -> None:
    """Write sequential chunks with response=True (required by HSP02 handler)."""
    if chunk <= 0 or len(data) <= chunk:
        await client.write_gatt_char(char_uuid, data, response=True)
        return
    for offset in range(0, len(data), chunk):
        piece = data[offset : offset + chunk]
        await client.write_gatt_char(char_uuid, piece, response=True)
        await asyncio.sleep(0.02)


async def cmd_scan(args: argparse.Namespace) -> int:
    print(f"[{ts()}] Scanning BLE for {args.timeout:.0f}s...")
    discovered = await BleakScanner.discover(timeout=args.timeout, return_adv=True)
    rows = []
    for dev, adv in discovered.values():
        name = dev.name or adv.local_name or ""
        if args.all or "QBO_P_" in name or "QUBO_P_" in name:
            rows.append((adv.rssi, dev.address, name or "<unnamed>"))
    rows.sort(reverse=True)
    if not rows:
        print("No QBO_P_* plugs found. Retry with `--all` or check plug power/range.")
        return 1
    for rssi, addr, name in rows:
        print(f"  {addr}  RSSI={rssi:>4} dBm  name={name}")
    return 0


async def cmd_inspect(args: argparse.Namespace) -> int:
    dev = await find_plug(args.address, timeout=args.timeout)
    print(f"[{ts()}] Connecting unbonded to {dev.name} ({dev.address})...")
    async with BleakClient(dev, timeout=15.0) as client:
        print(f"[{ts()}] Connected. MTU={client.mtu_size}")
        print("\nGATT Services & Characteristics:")
        for svc in client.services:
            print(f"  Service {svc.uuid} ({svc.description})")
            for ch in svc.characteristics:
                props = ",".join(ch.properties)
                print(f"    Char  {ch.uuid}  [{props}]")

        print("\nUnauthenticated Reads:")
        for label, uuid in [("dd01 (model)", DD01), ("dd02 (relay)", DD02), ("dd03 (status)", DD03), ("dd04 (telemetry)", DD04)]:
            try:
                val = await read_ascii(client, uuid)
                print(f"  {label}: {val!r}")
            except Exception as exc:
                print(f"  {label}: ERROR -> {exc}")
    return 0


async def cmd_poll(args: argparse.Namespace) -> int:
    v_filter = VoltageCarryFilter()
    total_wh = 0.0
    last_ts: Optional[float] = None
    end_at = time.monotonic() + args.duration if args.duration > 0 else None
    client: Optional[BleakClient] = None

    print(f"[{ts()}] Starting poll (interval={args.interval}s, duration={'forever' if end_at is None else f'{args.duration}s'})")
    try:
        while end_at is None or time.monotonic() < end_at:
            try:
                if client is None or not client.is_connected:
                    dev = await find_plug(args.address, timeout=10.0)
                    client = BleakClient(dev, timeout=15.0)
                    await client.connect()
                    last_ts = None  # Never integrate across disconnect gaps
                    status = await read_ascii(client, DD03)
                    print(f"[{ts()}] Connected to {dev.address} (dd03={status!r})")

                raw_dd04 = await read_ascii(client, DD04)
                raw_dd02 = (await read_ascii(client, DD02)).strip()
                raw_dd03 = await read_ascii(client, DD03)
                now = time.monotonic()
                parsed = parse_dd04(raw_dd04, v_filter, now)

                if parsed is None:
                    print(f"[{ts()}] DROPPED corrupt dd04={raw_dd04!r} dd02={raw_dd02!r} dd03={raw_dd03!r}")
                else:
                    if last_ts is not None:
                        dt = now - last_ts
                        if dt <= args.interval * 3.0:
                            total_wh += parsed["watts"] * dt / 3600.0
                        else:
                            print(f"[{ts()}] GAP detected ({dt:.1f}s > 3x interval); skipped integration")
                    last_ts = now
                    v_str = "None" if parsed["voltage_v"] is None else f"{parsed['voltage_v']:.2f}V"
                    print(
                        f"[{ts()}] relay={raw_dd02} status={raw_dd03.strip()!r} "
                        f"W={parsed['watts']:.2f} V={v_str} I={parsed['current_a']:.3f}A "
                        f"total={total_wh:.4f}Wh raw={parsed['raw']!r}"
                    )
            except (BleakError, TimeoutError, RuntimeError, OSError) as exc:
                print(f"[{ts()}] BLE error: {exc}; resetting link in 3s...")
                if client is not None:
                    try:
                        await client.disconnect()
                    except Exception:
                        pass
                    client = None
                last_ts = None
                await asyncio.sleep(3.0)
                continue

            await asyncio.sleep(args.interval)
    finally:
        if client is not None and client.is_connected:
            await client.disconnect()
    return 0


async def cmd_provision(args: argparse.Namespace) -> int:
    if not args.ssid:
        raise ValueError("--ssid is required (2.4 GHz Wi-Fi SSID)")
    frame = build_provision_frame(args.ssid, args.password, args.key)
    print(f"[{ts()}] Built ee01 provisioning frame ({len(frame)} bytes) for SSID={args.ssid!r}")
    if args.dry_run:
        print(frame.decode("utf-8"))
        return 0

    dev = await find_plug(args.address, timeout=args.timeout)
    async with BleakClient(dev, timeout=15.0) as client:
        status_before = await read_ascii(client, DD03)
        relay_before = (await read_ascii(client, DD02)).strip()
        print(f"[{ts()}] Before: dd03={status_before!r} dd02={relay_before!r}")
        if status_before.strip("\x00\r\n ") != "S_01" and not args.force:
            print(
                f"[{ts()}] Plug is NOT in S_01 pairing mode (got {status_before!r}). "
                "Hold the physical button ~10s until LED blinks rapidly, or pass --force."
            )
            return 2

        print(f"[{ts()}] Writing ee01 in {args.chunk}-byte chunks...")
        try:
            await write_chunked(client, EE01, frame, chunk=args.chunk)
        except BleakError as exc:
            print(f"[{ts()}] BLE dropped right after ee01 write ({exc}); continuing to verify...")

    print(f"[{ts()}] Waiting 10s for plug reboot / Wi-Fi join...")
    await asyncio.sleep(10.0)

    status_after = ""
    relay_after = ""
    deadline = time.monotonic() + 25.0
    while time.monotonic() < deadline:
        try:
            dev2 = await find_plug(args.address or dev.address, timeout=10.0)
            async with BleakClient(dev2, timeout=15.0) as client2:
                while time.monotonic() < deadline:
                    status_after = await read_ascii(client2, DD03)
                    cleaned = status_after.strip("\x00\r\n ")
                    if cleaned in ("S_01", "E_02", "E_05", "S_06"):
                        relay_after = (await read_ascii(client2, DD02)).strip()
                        print(f"[{ts()}] After provisioning: dd03={status_after!r} dd02={relay_after!r}")
                        if cleaned in ("S_01", "E_02"):
                            print(f"[!] Wi-Fi join failed (dd03={cleaned!r}). Check your 2.4 GHz SSID and password.")
                            return 1
                        print(f"[OK] Plug transitioned to {cleaned} (expected: E_05 when on local Wi-Fi without Qubo cloud tokens).")
                        return 0
                    await asyncio.sleep(1.5)
        except (BleakError, TimeoutError, RuntimeError, OSError):
            await asyncio.sleep(2.0)

    print(f"[!] Timed out waiting for dd03 to settle (last dd03={status_after!r}). Run `inspect` to check status.")
    return 1


async def cmd_relay(args: argparse.Namespace) -> int:
    frame = build_relay_frame(args.state, args.key)
    print(f"[{ts()}] Relay target={args.state} frame ({len(frame)} B): {frame.decode('utf-8')}")

    dev = await find_plug(args.address, timeout=args.timeout)
    target_addr = dev.address
    before: str
    dropped = False

    async with BleakClient(dev, timeout=15.0) as client:
        before = (await read_ascii(client, DD02)).strip()
        print(f"[{ts()}] dd02 before={before!r}")
        try:
            await write_chunked(client, DD02, frame, chunk=args.chunk)
        except BleakError as exc:
            print(f"[{ts()}] Link dropped during/after dd02 write ({exc}); reconnecting to verify...")
            dropped = True

        if not dropped:
            await asyncio.sleep(1.5)
            try:
                after = (await read_ascii(client, DD02)).strip()
                print(f"[{ts()}] dd02 after={after!r}")
                expected = "1" if args.state == "on" else "0"
                return 0 if after == expected else 1
            except BleakError:
                dropped = True

    if dropped:
        await asyncio.sleep(2.5)
        dev2 = await find_plug(target_addr, timeout=10.0)
        async with BleakClient(dev2, timeout=15.0) as client2:
            after = (await read_ascii(client2, DD02)).strip()
            print(f"[{ts()}] dd02 after reconnect={after!r}")
            expected = "1" if args.state == "on" else "0"
            return 0 if after == expected else 1
    return 1


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_scan = sub.add_parser("scan", help="Scan for QBO_P_* BLE devices")
    p_scan.add_argument("--timeout", type=float, default=8.0)
    p_scan.add_argument("--all", action="store_true", help="Show all nearby BLE devices")

    p_insp = sub.add_parser("inspect", help="Read GATT map and dd01..dd04 (unauthenticated)")
    p_insp.add_argument("--address", help="BLE MAC address (auto-discovers single QBO_P_* if omitted)")
    p_insp.add_argument("--timeout", type=float, default=10.0)

    p_poll = sub.add_parser("poll", help="Poll dd04 telemetry continuously")
    p_poll.add_argument("--address", help="BLE MAC address")
    p_poll.add_argument("--interval", type=float, default=1.5)
    p_poll.add_argument("--duration", type=float, default=60.0, help="Seconds to run (0 = until Ctrl+C)")

    p_prov = sub.add_parser("provision", help="Write 2.4 GHz Wi-Fi + custom securityKey over ee01")
    p_prov.add_argument("--address", help="BLE MAC address")
    p_prov.add_argument("--ssid", required=True, help="2.4 GHz Wi-Fi SSID")
    p_prov.add_argument("--password", default="", help="Wi-Fi password")
    p_prov.add_argument("--key", default=DEFAULT_KEY, help="16-char AES-128 securityKey to install")
    p_prov.add_argument("--chunk", type=int, default=20)
    p_prov.add_argument("--timeout", type=float, default=10.0)
    p_prov.add_argument("--dry-run", action="store_true")
    p_prov.add_argument("--force", action="store_true", help="Send even if dd03 != S_01")

    p_rel = sub.add_parser("relay", help="Toggle relay ON/OFF via dd02")
    p_rel.add_argument("state", choices=("on", "off"))
    p_rel.add_argument("--address", help="BLE MAC address")
    p_rel.add_argument("--key", default=DEFAULT_KEY, help="Installed 16-char securityKey")
    p_rel.add_argument("--chunk", type=int, default=20)
    p_rel.add_argument("--timeout", type=float, default=10.0)

    return ap


def main() -> int:
    args = build_parser().parse_args()
    try:
        if args.cmd == "scan":
            return asyncio.run(cmd_scan(args))
        if args.cmd == "inspect":
            return asyncio.run(cmd_inspect(args))
        if args.cmd == "poll":
            return asyncio.run(cmd_poll(args))
        if args.cmd == "provision":
            return asyncio.run(cmd_provision(args))
        if args.cmd == "relay":
            return asyncio.run(cmd_relay(args))
    except KeyboardInterrupt:
        print(f"\n[{ts()}] Stopped by user.")
        return 0
    except Exception as exc:
        print(f"[{ts()}] ERROR: {exc}", file=sys.stderr)
        return 1
    return 1


if __name__ == "__main__":
    sys.exit(main())
