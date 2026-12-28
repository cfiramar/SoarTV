#!/usr/bin/env python3
"""
Multi-TV Household Fleet Registry & Per-TV Deployment CLI (`tv_fleet.py`).

Why:
  A household running SoarTV across multiple independent TVs (for example, a Living Room Google TV
  with PC Gaming enabled and a Bedroom Android TV streaming box with Gaming hidden) needs a safe,
  explicit per-TV workflow that never deploys to or mutates unselected TVs, never drops ADB
  connections unexpectedly, and automatically resolves DHCP IP changes from Supabase `tv_devices`.

What:
  - Reads git-ignored `tvs.local.json` from the canonical repository root (template: `tvs.example.json`).
  - `list`: Lists all registered TVs, their rooms, per-TV tab settings, live IPs, and backup presence.
  - `backup --tv <alias>`: Captures an immutable pre-install native state backup via `tv_state_backup.py`.
  - `deploy --tv <alias> [--all]`: Installs `SoarTV.apk`, links 3-key cloud sync (`--link-tv`), applies
    per-TV tab flags (`enable_gaming`, `enable_smarthome`, `enable_mirror`, `update_asset`), seeds the
    host ADB keypair for Android 14 loopback `HomeMode` when configured, and grants runtime permissions —
    strictly targeting ONLY the selected TV(s) and keeping ADB connected (`--keep-connected`).
  - `status --tv <alias> [--all]`: Runs read-only health checks (ADB, SoarTV version, HOME, `:8484`, crashes).

Usage:
  python3 SoarTV-launcher/tools/tv_fleet.py list
  python3 SoarTV-launcher/tools/tv_fleet.py backup --tv bedroom
  python3 SoarTV-launcher/tools/tv_fleet.py deploy --tv bedroom
  python3 SoarTV-launcher/tools/tv_fleet.py status --tv bedroom
"""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import send_key  # noqa: E402
import tv_state_backup  # noqa: E402

SCHEMA_VERSION = 1
DEFAULT_REGISTRY_FILENAME = "tvs.local.json"
DEFAULT_APK_REL_PATH = Path("SoarTV-launcher") / "SoarTV.apk"


@dataclass
class TvTarget:
    """Immutable-friendly specification for a single household TV managed by `tv_fleet.py`."""

    alias: str
    name: str
    room: str
    ip: str
    adb_port: int = 5555
    platform: str = "android-tv"
    brand: str = "GENERIC"
    model: str = ""
    mac: str = ""
    device_id: str = ""
    tabs: Dict[str, str] = field(default_factory=dict)
    update_asset: str = "SoarTV.apk"
    seed_adb_key: bool = True
    backup_file: str = ""

    @property
    def adb_serial(self) -> str:
        """Returns the normalized `<ip>:<port>` ADB endpoint for this TV."""
        clean_ip = self.ip.strip()
        if not clean_ip:
            raise ValueError(f"TV '{self.alias}' has no IP address configured.")
        return clean_ip if ":" in clean_ip else f"{clean_ip}:{self.adb_port}"

    @classmethod
    def from_dict(cls, alias: str, raw: Dict[str, Any]) -> "TvTarget":
        """Deserializes one entry from `tvs.local.json`."""
        raw_tabs = raw.get("tabs") or {}
        tabs: Dict[str, str] = {}
        for tab_key in ("gaming", "smarthome", "mirror"):
            if tab_key in raw_tabs and str(raw_tabs[tab_key]).strip():
                tabs[tab_key] = str(raw_tabs[tab_key]).strip().lower()
        return cls(
            alias=alias.strip(),
            name=str(raw.get("name") or alias).strip(),
            room=str(raw.get("room") or "Living Room").strip(),
            ip=str(raw.get("ip") or "").strip(),
            adb_port=int(raw.get("adb_port") or 5555),
            platform=str(raw.get("platform") or "android-tv").strip(),
            brand=str(raw.get("brand") or "GENERIC").strip(),
            model=str(raw.get("model") or "").strip(),
            mac=str(raw.get("mac") or "").strip(),
            device_id=str(raw.get("device_id") or "").strip(),
            tabs=tabs,
            update_asset=str(raw.get("update_asset") or "SoarTV.apk").strip(),
            seed_adb_key=bool(raw.get("seed_adb_key", True)),
            backup_file=str(raw.get("backup_file") or "").strip(),
        )

    def to_dict(self) -> Dict[str, Any]:
        """Serializes this TV entry back to a JSON-compatible dictionary."""
        return {
            "name": self.name,
            "room": self.room,
            "ip": self.ip,
            "adb_port": self.adb_port,
            "platform": self.platform,
            "brand": self.brand,
            "model": self.model,
            "mac": self.mac,
            "device_id": self.device_id,
            "tabs": dict(self.tabs),
            "update_asset": self.update_asset,
            "seed_adb_key": self.seed_adb_key,
            "backup_file": self.backup_file,
        }


class TvFleetRegistry:
    """
    Loads, enriches, and resolves household TV targets from `tvs.local.json` (falling back cleanly
    to `.env` `TV_*` for legacy single-TV setups).
    """

    def __init__(self, repo_root: Optional[Path] = None, registry_path: Optional[Path] = None) -> None:
        self.repo_root = (repo_root or tv_state_backup.REPO_ROOT).resolve()
        self.registry_path = registry_path or (self.repo_root / DEFAULT_REGISTRY_FILENAME)
        self.default_tv: str = ""
        self._targets: Dict[str, TvTarget] = {}
        self.load()

    def load(self) -> None:
        """Loads TV entries from `tvs.local.json`, or synthesizes a single `primary` entry from `.env`."""
        self._targets.clear()
        if self.registry_path.is_file():
            data = json.loads(self.registry_path.read_text(encoding="utf-8"))
            self.default_tv = str(data.get("default_tv") or "").strip()
            for alias, raw in (data.get("tvs") or {}).items():
                if isinstance(raw, dict) and alias.strip():
                    self._targets[alias.strip()] = TvTarget.from_dict(alias.strip(), raw)
            if not self.default_tv and self._targets:
                self.default_tv = next(iter(self._targets))
            return

        env_cfg = send_key.load_local_config_map(str(self.repo_root))
        ip = env_cfg.get("tv_ip", "").strip()
        if ip:
            self._targets["primary"] = TvTarget(
                alias="primary",
                name="Primary TV",
                room="Living Room",
                ip=ip,
                adb_port=int(env_cfg.get("tv_adb_port") or 5555),
                model=env_cfg.get("tv_model", "").strip(),
                mac=env_cfg.get("tv_mac", "").strip(),
            )
            self.default_tv = "primary"

    def save(self) -> None:
        """Persists the fleet registry back to `tvs.local.json` atomically."""
        payload = {
            "schema_version": SCHEMA_VERSION,
            "default_tv": self.default_tv,
            "tvs": {alias: target.to_dict() for alias, target in self._targets.items()},
        }
        tmp = self.registry_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
        tmp.replace(self.registry_path)

    def all_targets(self) -> List[TvTarget]:
        """Returns all registered TV targets in deterministic order."""
        return list(self._targets.values())

    def get(self, alias: str) -> TvTarget:
        """Looks up a single TV target by alias (case-insensitive)."""
        clean = alias.strip().lower()
        for key, target in self._targets.items():
            if key.lower() == clean:
                return target
        known = ", ".join(sorted(self._targets)) or "(none)"
        raise KeyError(f"Unknown TV alias '{alias}'. Configured TVs: {known}")

    def resolve_selection(self, aliases: Optional[Sequence[str]] = None, select_all: bool = False) -> List[TvTarget]:
        """
        Resolves the exact target TVs requested by the user.

        Safety invariant:
          Never silently falls back to `--all` when a command mutates devices; callers must pass
          explicit `--tv <alias>` or explicit `--all`.
        """
        if select_all:
            if not self._targets:
                raise ValueError(f"No TVs configured in {self.registry_path}.")
            return self.all_targets()
        if aliases:
            selected: List[TvTarget] = []
            seen = set()
            for a in aliases:
                tv = self.get(a)
                if tv.alias not in seen:
                    seen.add(tv.alias)
                    selected.append(tv)
            return selected
        raise ValueError("Specify `--tv <alias>` (repeatable) or `--all` explicitly.")

    def enrich_from_cloud_records(self, cloud_tvs: Sequence[Dict[str, Any]]) -> int:
        """
        Updates in-memory target IPs and device IDs from Supabase `tv_devices` records when matched
        by `device_id` or (`room_name` + `name`), surviving router DHCP reassignments automatically.
        """
        updated = 0
        for target in self._targets.values():
            matched: Optional[Dict[str, Any]] = None
            if target.device_id:
                for rec in cloud_tvs:
                    if str(rec.get("device_id") or "").strip() == target.device_id:
                        matched = rec
                        break
            if matched is None:
                for rec in cloud_tvs:
                    rec_name = str(rec.get("device_name") or "").strip().lower()
                    rec_room = str(rec.get("room_name") or "").strip().lower()
                    if rec_name == target.name.lower() or (rec_room and rec_room == target.room.lower()):
                        matched = rec
                        break
            if matched is None:
                continue
            cloud_ip = str(matched.get("lan_ip") or "").strip()
            cloud_id = str(matched.get("device_id") or "").strip()
            if cloud_ip and cloud_ip != target.ip:
                target.ip = cloud_ip
                updated += 1
            if cloud_id and not target.device_id:
                target.device_id = cloud_id
                updated += 1
        return updated


class TvFleetManager:
    """Executes safe, strictly-scoped per-TV backup, deploy, and status workflows."""

    def __init__(self, registry: TvFleetRegistry, local_worktree_root: Optional[Path] = None) -> None:
        self.registry = registry
        self.worktree_root = (local_worktree_root or Path(__file__).resolve().parent.parent.parent).resolve()

    def build_per_tv_secret_flags(self, target: TvTarget) -> List[str]:
        """Builds the `--set key=value` argument pairs for `send_key.py` from a TV's profile."""
        pairs: List[str] = []
        mapping = {
            "gaming": "enable_gaming",
            "smarthome": "enable_smarthome",
            "mirror": "enable_mirror",
        }
        for tab_key, secret_name in mapping.items():
            val = target.tabs.get(tab_key, "").strip().lower()
            if val in ("true", "false", "auto"):
                pairs.append(f"{secret_name}={val}")
        if target.update_asset and target.update_asset != "SoarTV.apk":
            pairs.append(f"update_asset={target.update_asset}")
        return pairs

    def _adb_bin(self) -> str:
        adb_bin = tv_state_backup._resolve_adb_binary()
        if not adb_bin:
            raise RuntimeError("`adb` binary not found in PATH or Android SDK.")
        return adb_bin

    def _run_adb(self, serial: str, *args: str, timeout: int = 60) -> subprocess.CompletedProcess[str]:
        adb_bin = self._adb_bin()
        subprocess.run(
            [adb_bin, "connect", serial],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=15,
        )
        return subprocess.run(
            [adb_bin, "-s", serial, *args],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )

    def backup_target(self, target: TvTarget, force: bool = False) -> Path:
        """Captures an immutable native pre-install backup into canonical `tv-backups/` without disconnecting ADB."""
        mgr = tv_state_backup.TvStateBackupManager(tv_state_backup.SubprocessAdbExecutor())
        snapshot = mgr.capture(target.adb_serial, keep_connected=True)
        out_path: Optional[Path] = None
        if target.backup_file:
            p = Path(target.backup_file)
            out_path = p if p.is_absolute() else (self.registry.repo_root / p)
        saved = mgr.save_backup(
            snapshot,
            output_path=out_path,
            backup_dir=self.registry.repo_root / "tv-backups",
            force=force,
            alias=target.alias,
        )
        return saved

    def deploy_target(
        self,
        target: TvTarget,
        apk_path: Optional[Path] = None,
        skip_install: bool = False,
        link_cloud: bool = True,
    ) -> Dict[str, Any]:
        """
        Deploys SoarTV strictly to `target` without touching any other TV and without disconnecting ADB.
        """
        serial = target.adb_serial
        resolved_apk = apk_path or (self.worktree_root / DEFAULT_APK_REL_PATH)
        if not skip_install:
            if not resolved_apk.is_file():
                raise FileNotFoundError(f"SoarTV.apk not found at {resolved_apk}. Build it first with `./build.sh`.")
            inst = self._run_adb(serial, "install", "-r", str(resolved_apk), timeout=120)
            combined = f"{inst.stdout}\n{inst.stderr}".strip()
            if inst.returncode != 0 or "Success" not in combined:
                raise RuntimeError(f"APK install failed on {target.alias} ({serial}): {combined}")

        # Push 3-key cloud link + per-TV tab flags + optional Android 14 host ADB key (never disconnecting ADB!)
        send_cmd = [sys.executable, str(TOOLS_DIR / "send_key.py"), serial, "--keep-connected"]
        if link_cloud:
            send_cmd.extend(["--link-tv", "--name", target.name, "--room", target.room])
        if target.seed_adb_key:
            send_cmd.append("--seed-adb-key")
        for pair in self.build_per_tv_secret_flags(target):
            send_cmd.extend(["--set", pair])

        if len(send_cmd) > 4:
            pushed = subprocess.run(
                send_cmd,
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=90,
            )
            if pushed.returncode != 0:
                raise RuntimeError(
                    f"send_key.py failed on {target.alias} ({serial}): {(pushed.stdout + pushed.stderr).strip()}"
                )

        # Grant helpful runtime permissions cleanly (ignore unsupported permissions on older SDKs)
        for perm in (
            "com.android.providers.tv.permission.READ_TV_LISTINGS",
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_SCAN",
        ):
            self._run_adb(serial, "shell", "pm", "grant", "io.soartv", perm, timeout=15)

        return self.check_status(target)

    def check_status(self, target: TvTarget) -> Dict[str, Any]:
        """Performs a read-only live health check against `target` without disconnecting ADB."""
        serial = target.adb_serial
        out: Dict[str, Any] = {
            "alias": target.alias,
            "name": target.name,
            "room": target.room,
            "serial": serial,
            "adb_online": False,
            "home_role": "",
            "soartv_version": "",
            "remote_http_ok": False,
            "tabs": dict(target.tabs),
        }
        probe = self._run_adb(
            serial,
            "shell",
            "echo HOME=$(cmd role get-role-holders --user 0 android.app.role.HOME 2>/dev/null); "
            "dumpsys package io.soartv | grep -E 'versionName=|lastUpdateTime=' | head -n 2",
            timeout=20,
        )
        if probe.returncode == 0 and "HOME=" in probe.stdout:
            out["adb_online"] = True
            for line in probe.stdout.splitlines():
                s = line.strip()
                if s.startswith("HOME="):
                    out["home_role"] = s[5:].strip()
                elif "versionName=" in s:
                    out["soartv_version"] = s
        try:
            url = f"http://{target.ip}:8484/api/status"
            with urllib.request.urlopen(url, timeout=3) as resp:
                if resp.status == 200:
                    data = json.loads(resp.read().decode("utf-8"))
                    out["remote_http_ok"] = True
                    out["live_enabled_tabs"] = data.get("enabledTabs")
                    out["live_tv_room"] = data.get("tvRoom")
        except Exception:
            pass
        return out


def _try_fetch_cloud_tvs(repo_root: Path) -> List[Dict[str, Any]]:
    try:
        cfg = send_key.load_local_config_map(str(repo_root))
        return send_key.fetch_household_tv_devices(
            cfg.get("supabase_url", ""),
            cfg.get("supabase_anon_key", ""),
            cfg.get("household_key", ""),
        )
    except Exception:
        return []


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Manage multiple household SoarTV devices safely (list, backup, deploy, status)."
    )
    parser.add_argument(
        "--registry",
        metavar="PATH",
        help="Optional explicit path to tvs.local.json (defaults to <repo-root>/tvs.local.json).",
    )
    parser.add_argument(
        "--no-cloud-ip",
        action="store_true",
        help="Skip refreshing TV LAN IPs from Supabase tv_devices.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("list", help="List all configured household TVs, rooms, tab overrides, and backups.")

    p_backup = sub.add_parser("backup", help="Capture immutable pre-install native backup for selected TV(s).")
    p_backup.add_argument("--tv", action="append", dest="tvs", help="TV alias from tvs.local.json (repeatable).")
    p_backup.add_argument("--all", action="store_true", dest="select_all", help="Target all configured TVs.")
    p_backup.add_argument("--force", action="store_true", help="Overwrite an existing initial backup.")

    p_deploy = sub.add_parser("deploy", help="Install SoarTV.apk and apply per-TV cloud link & tab flags.")
    p_deploy.add_argument("--tv", action="append", dest="tvs", help="TV alias from tvs.local.json (repeatable).")
    p_deploy.add_argument("--all", action="store_true", dest="select_all", help="Deploy to all configured TVs.")
    p_deploy.add_argument("--apk", metavar="PATH", help="Explicit SoarTV.apk path.")
    p_deploy.add_argument("--skip-install", action="store_true", help="Skip adb install and only push secrets/flags.")
    p_deploy.add_argument("--no-link-cloud", action="store_true", help="Skip 3-key Supabase cloud linking.")

    p_status = sub.add_parser("status", help="Check live ADB, HOME role, and :8484 status for selected TV(s).")
    p_status.add_argument("--tv", action="append", dest="tvs", help="TV alias from tvs.local.json (repeatable).")
    p_status.add_argument("--all", action="store_true", dest="select_all", help="Check all configured TVs.")

    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    args = _build_parser().parse_args(argv)
    reg_path = Path(args.registry) if args.registry else None
    registry = TvFleetRegistry(registry_path=reg_path)
    if not args.no_cloud_ip:
        registry.enrich_from_cloud_records(_try_fetch_cloud_tvs(registry.repo_root))
    manager = TvFleetManager(registry)

    if args.command == "list":
        rows = []
        for tv in registry.all_targets():
            backup_exists = bool(tv.backup_file and (registry.repo_root / tv.backup_file).is_file())
            rows.append({
                "alias": tv.alias,
                "name": tv.name,
                "room": tv.room,
                "adb": f"{tv.ip}:{tv.adb_port}" if tv.ip else "(unset)",
                "brand": tv.brand,
                "model": tv.model,
                "tabs": tv.tabs,
                "update_asset": tv.update_asset,
                "backup_present": backup_exists,
            })
        print(json.dumps(rows, indent=2))
        return 0

    targets = registry.resolve_selection(aliases=args.tvs, select_all=args.select_all)

    if args.command == "backup":
        for tv in targets:
            saved = manager.backup_target(tv, force=args.force)
            print(f"[{tv.alias}] Saved backup: {saved}")
        return 0

    if args.command == "deploy":
        apk_path = Path(args.apk) if args.apk else None
        for tv in targets:
            st = manager.deploy_target(
                tv,
                apk_path=apk_path,
                skip_install=args.skip_install,
                link_cloud=not args.no_link_cloud,
            )
            print(f"[{tv.alias}] Deployed -> {json.dumps(st)}")
        return 0

    if args.command == "status":
        results = [manager.check_status(tv) for tv in targets]
        print(json.dumps(results, indent=2))
        return 0

    return 2


if __name__ == "__main__":
    sys.exit(main())
