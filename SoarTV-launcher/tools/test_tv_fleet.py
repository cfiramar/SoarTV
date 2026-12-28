"""
Unit tests for `tv_fleet.py` (Multi-TV Household Fleet Registry & Per-TV Deployment CLI).

Covers:
  1. Loading multi-TV profiles from `tvs.local.json` with independent per-TV tab settings.
  2. Strict per-TV selection invariant: targeting `--tv bedroom` NEVER includes `living-room`,
     and omitting both `--tv` and `--all` fails safely instead of broadcasting.
  3. Live DHCP IP enrichment from Supabase `tv_devices` matched by `device_id` or `room_name`.
  4. Per-TV `send_key.py --set` flag generation (`enable_gaming`, `enable_smarthome`, `enable_mirror`,
     and optional per-TV `update_asset`).
"""
from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

from tv_fleet import TvFleetManager, TvFleetRegistry, TvTarget


class TvFleetTests(unittest.TestCase):
    """Verifies safe multi-TV registry resolution, IP enrichment, and per-TV flag isolation."""

    def _write_sample_registry(self, root: Path) -> Path:
        reg_path = root / "tvs.local.json"
        reg_path.write_text(
            json.dumps(
                {
                    "schema_version": 1,
                    "default_tv": "living-room",
                    "tvs": {
                        "living-room": {
                            "name": "Living Room",
                            "room": "Living Room",
                            "ip": "192.168.1.50",
                            "adb_port": 5555,
                            "brand": "XIAOMI",
                            "model": "SampleTV-4K",
                            "device_id": "uuid-living-room",
                            "tabs": {"gaming": "true", "smarthome": "true", "mirror": "true"},
                            "update_asset": "SoarTV.apk",
                        },
                        "bedroom": {
                            "name": "Bedroom TV",
                            "room": "Bedroom",
                            "ip": "192.168.1.51",
                            "adb_port": 5555,
                            "brand": "MECOOL",
                            "model": "4K Android TV Box",
                            "device_id": "",
                            "tabs": {"gaming": "false", "smarthome": "true", "mirror": "true"},
                            "update_asset": "SoarTV-bedroom.apk",
                        },
                    },
                },
                indent=2,
            ),
            encoding="utf-8",
        )
        return reg_path

    def test_selection_strictly_isolates_targeted_tv(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            reg = TvFleetRegistry(repo_root=root, registry_path=self._write_sample_registry(root))

            bedroom_only = reg.resolve_selection(aliases=["bedroom"], select_all=False)
            self.assertEqual(["bedroom"], [t.alias for t in bedroom_only])
            self.assertEqual("192.168.1.51:5555", bedroom_only[0].adb_serial)

            all_tvs = reg.resolve_selection(aliases=None, select_all=True)
            self.assertEqual(["living-room", "bedroom"], [t.alias for t in all_tvs])

            # Must refuse implicit empty selection so mutating actions never broadcast accidentally
            with self.assertRaises(ValueError):
                reg.resolve_selection(aliases=None, select_all=False)

    def test_cloud_ip_enrichment_updates_dhcp_changes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            reg = TvFleetRegistry(repo_root=root, registry_path=self._write_sample_registry(root))

            changed = reg.enrich_from_cloud_records(
                [
                    {
                        "device_id": "uuid-living-room",
                        "device_name": "Living Room",
                        "room_name": "Living Room",
                        "lan_ip": "192.168.1.77",
                    },
                    {
                        "device_id": "uuid-bedroom-new",
                        "device_name": "Bedroom TV",
                        "room_name": "Bedroom",
                        "lan_ip": "192.168.1.88",
                    },
                ]
            )
            self.assertGreaterEqual(changed, 2)
            self.assertEqual("192.168.1.77", reg.get("living-room").ip)
            self.assertEqual("192.168.1.88", reg.get("bedroom").ip)
            self.assertEqual("uuid-bedroom-new", reg.get("bedroom").device_id)

    def test_per_tv_secret_flags_respect_independent_tabs_and_asset(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            reg = TvFleetRegistry(repo_root=root, registry_path=self._write_sample_registry(root))
            mgr = TvFleetManager(reg, local_worktree_root=root)

            bedroom_flags = mgr.build_per_tv_secret_flags(reg.get("bedroom"))
            self.assertEqual(
                [
                    "enable_gaming=false",
                    "enable_smarthome=true",
                    "enable_mirror=true",
                    "update_asset=SoarTV-bedroom.apk",
                ],
                bedroom_flags,
            )

            living_flags = mgr.build_per_tv_secret_flags(reg.get("living-room"))
            self.assertEqual(
                [
                    "enable_gaming=true",
                    "enable_smarthome=true",
                    "enable_mirror=true",
                ],
                living_flags,
            )


if __name__ == "__main__":
    unittest.main()
