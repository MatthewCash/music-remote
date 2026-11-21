import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import unittest
from unittest.mock import patch

SOURCE = Path(__file__).resolve().parents[1] / "native/volume.py"
spec = importlib.util.spec_from_file_location("volume_host", SOURCE)
host = importlib.util.module_from_spec(spec)
spec.loader.exec_module(host)


class VolumeTest(unittest.TestCase):
    @patch.object(host.subprocess, "run")
    def test_adjust_caps_default_output_and_reports_actual_state(self, run):
        run.side_effect = [subprocess.CompletedProcess([], 0, ""), subprocess.CompletedProcess([], 0, "Volume: 0.65 [MUTED]\n")]
        self.assertEqual(host.volume({"op": "adjust", "delta": 2}), {"ok": True, "level": .65, "muted": True})
        self.assertEqual(run.call_args_list[0].args[0], ["wpctl", "set-volume", "--limit", "1.0", "@DEFAULT_AUDIO_SINK@", "2%+"])
        self.assertEqual(run.call_args.kwargs["timeout"], 2)
        self.assertEqual(run.call_args.kwargs["env"]["LC_ALL"], "C")
        self.assertEqual(run.call_args.kwargs["env"]["PIPEWIRE_CONFIG_NAME"], str(SOURCE.with_name("volume-client.conf")))

    @patch.dict(os.environ, {"PIPEWIRE_CONFIG_NAME": "/untrusted/client.conf"})
    @patch.object(host.subprocess, "run")
    def test_manager_config_is_scoped_to_wpctl_and_overrides_inherited_config(self, run):
        run.return_value = subprocess.CompletedProcess([], 0, "Volume: 0.10\n")
        host.volume({"op": "get"})
        config = Path(run.call_args.kwargs["env"]["PIPEWIRE_CONFIG_NAME"])
        self.assertTrue(config.is_file())
        self.assertIn("media.category = Manager", config.read_text())
        self.assertEqual(os.environ["PIPEWIRE_CONFIG_NAME"], "/untrusted/client.conf")

    @patch.object(host.subprocess, "run")
    def test_mute_and_down(self, run):
        run.return_value = subprocess.CompletedProcess([], 0, "Volume: 0.10\n")
        host.volume({"op": "adjust", "delta": -2})
        self.assertEqual(run.call_args_list[0].args[0][-1], "2%-")
        run.reset_mock()
        host.volume({"op": "mute"})
        self.assertEqual(run.call_args_list[0].args[0], ["wpctl", "set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"])

    @patch.object(host.subprocess, "run")
    def test_rejects_arbitrary_commands_arguments_devices_and_types(self, run):
        for value in [[], None, {}, {"op": "shell", "command": "bad"}, {"op": "get", "sink": "other"},
                      {"op": "adjust", "delta": True}, {"op": "adjust", "delta": 2.0}, {"op": "adjust", "delta": 5},
                      {"op": "adjust", "delta": 100}, {"op": "adjust", "delta": "5%+;bad"}]:
            with self.subTest(value=value), self.assertRaises(ValueError):
                host.volume(value)
        run.assert_not_called()

    @patch.object(host.subprocess, "run")
    def test_rejects_unexpected_status(self, run):
        for text in ["unexpected", "Volume: nan", "Volume: 99.0", "Volume: 0.4 [OTHER]"]:
            run.return_value = subprocess.CompletedProcess([], 0, text)
            with self.assertRaises(ValueError):
                host.volume({"op": "get"})

    def test_stdio_multiple_frames_and_no_logging_on_stdout(self):
        data = b""
        for request in [{"op": "bad"}, []]:
            raw = json.dumps(request).encode()
            data += struct.pack("=I", len(raw)) + raw
        result = subprocess.run([sys.executable, str(SOURCE)], input=data, capture_output=True, timeout=5)
        self.assertEqual(result.returncode, 0)
        stream = io.BytesIO(result.stdout)
        for _ in range(2):
            size = struct.unpack("=I", stream.read(4))[0]
            self.assertFalse(json.loads(stream.read(size))["ok"])
        self.assertEqual(stream.read(), b"")
        self.assertEqual(result.stderr, b"")

    def test_oversized_and_truncated_frames_exit(self):
        for data in [b"a", struct.pack("=I", 4097), struct.pack("=I", 9) + b"{}"]:
            result = subprocess.run([sys.executable, str(SOURCE)], input=data, capture_output=True, timeout=5)
            self.assertEqual(result.returncode, 1)
            self.assertEqual(result.stdout, b"")


if __name__ == "__main__":
    unittest.main()
