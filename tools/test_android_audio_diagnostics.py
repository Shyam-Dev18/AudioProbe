import unittest

from android_audio_diagnostics import (
    parse_audio_policy,
    parse_effect_descriptors,
    parse_output_routes,
    parse_properties,
)


class DiagnosticsParserTests(unittest.TestCase):
    def test_properties_extract_android_identity(self):
        parsed = parse_properties(
            "[ro.product.manufacturer]: [Motorola]\n"
            "[ro.product.model]: [edge test]\n"
            "[ro.build.version.sdk]: [37]\n"
        )
        self.assertEqual("Motorola", parsed["ro.product.manufacturer"])
        self.assertEqual("edge test", parsed["ro.product.model"])
        self.assertEqual("37", parsed["ro.build.version.sdk"])

    def test_vivo_style_policy_keeps_two_routes_and_does_not_invent_physical_count(self):
        policy = """
Available input devices:
  Device 1:
  - id: 19
  - tag name: Built-In Mic
  - type: AUDIO_DEVICE_IN_BUILTIN_MIC
  - address: bottom
  - Profiles:
      - sampling rates:8000, 44100, 48000
      - channel masks:0x000c, 0x0010, 0x0030
  Device 2:
  - id: 21
  - tag name: Built-In Back Mic
  - type: AUDIO_DEVICE_IN_BACK_MIC
  - address: back
  - Profiles:
      - sampling rates:8000, 44100, 48000
      - channel masks:0x000c, 0x0010, 0x0030
HW Modules dump:
"""
        result = parse_audio_policy(policy)
        self.assertEqual(2, result["logical_builtin_input_route_count"])
        self.assertEqual({19, 21}, {route["port_id"] for route in result["logical_builtin_input_routes"]})
        self.assertEqual([8000, 44100, 48000], result["logical_builtin_input_routes"][0]["sample_rates_hz"])
        self.assertIsNone(result["physical_microphone_count"])

    def test_modern_policy_does_not_count_bluetooth_as_builtin_microphones(self):
        policy = """
Available input devices (3):
  1. Port ID: 17; "Built-In Mic"; {AUDIO_DEVICE_IN_BUILTIN_MIC, @:bottom}
     - Profiles:
         sampling rates: 8000, 48000
         channel masks: 0x000c, 0x0010, 0x0030
  2. Port ID: 18; "Bluetooth Mic"; {AUDIO_DEVICE_IN_BLUETOOTH_SCO_HEADSET, @:address}
     - Profiles:
         sampling rates: 8000, 16000
         channel masks: 0x0010
  3. Port ID: 19; "Built-In Back Mic"; {AUDIO_DEVICE_IN_BACK_MIC, @:back}
     - Profiles:
         sampling rates: 8000, 48000
         channel masks: 0x000c, 0x0010, 0x0030
HW Module 1:
"""
        result = parse_audio_policy(policy)
        self.assertEqual(2, result["logical_builtin_input_route_count"])
        self.assertEqual(
            {"Built-In Mic", "Built-In Back Mic"},
            {route["label"] for route in result["logical_builtin_input_routes"]},
        )
        self.assertEqual(1, len(result["other_logical_input_routes"]))

    def test_output_routes_extract_speaker_profiles_from_modern_and_legacy_dumps(self):
        for policy in (
            """
Available output devices (1):
  1. Port ID: 2; "Speaker"; {AUDIO_DEVICE_OUT_SPEAKER, @:}
     - Profiles:
         sampling rates: 44100, 48000
         channel masks: 0x0001, 0x0003
HW Module 1:
""",
            """
Available output devices:
  Device 1:
  - id: 2
  - tag name: Speaker
  - type: AUDIO_DEVICE_OUT_SPEAKER
  - Profiles:
      - sampling rates:44100, 48000
      - channel masks:0x0001, 0x0003
HW Modules dump:
""",
        ):
            with self.subTest(policy=policy):
                routes = parse_output_routes(policy)
                speaker = next(route for route in routes if route["type"] == "AUDIO_DEVICE_OUT_SPEAKER")
                self.assertEqual([44100, 48000], speaker["sample_rates_hz"])
                self.assertEqual(["0x0001", "0x0003"], speaker["channel_masks"])

    def test_output_route_type_keeps_numeric_suffix(self):
        routes = parse_output_routes(
            'Available output devices (1):\n'
            '  1. Port ID: 31; "A2DP"; {AUDIO_DEVICE_OUT_BLUETOOTH_A2DP, @:address}\n'
            'HW Module 1:\n'
        )
        self.assertEqual("AUDIO_DEVICE_OUT_BLUETOOTH_A2DP", routes[0]["type"])

    def test_dolby_dap_active_state_requires_audio_policy_evidence(self):
        flinger = (
            "  - name: DAP\n"
            "  - implementor: Dolby Laboratories\n"
        )
        active = 'Music Effect? yes; "DAP"; Enabled; Active'
        inactive = 'Music Effect? no; "DAP"; Disabled; Idle'
        self.assertEqual(
            ["Dolby DAP (Dolby Laboratories): enabled, active (audio_policy reported)"],
            parse_effect_descriptors(flinger, active),
        )
        self.assertEqual(
            ["Dolby DAP (Dolby Laboratories): disabled, idle (audio_policy reported)"],
            parse_effect_descriptors(flinger, inactive),
        )
        self.assertEqual(
            ["Dolby DAP (Dolby Laboratories): descriptor reported; active state unknown"],
            parse_effect_descriptors(flinger),
        )

    def test_vendor_effect_lines_without_list_prefix_are_detected(self):
        effects = parse_effect_descriptors(
            "  Noise Suppression / Qualcomm Fluence\n"
            "  Acoustic Echo Canceler / Qualcomm Fluence\n"
        )
        self.assertEqual(["Acoustic Echo Canceler", "Noise Suppression"], effects)


if __name__ == "__main__":
    unittest.main()
