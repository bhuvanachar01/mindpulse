"""Tests for the AIMH BLE protocol v1 reference codec (stdlib unittest).

Run: python -m unittest test_aimh_ble_protocol -v   (from firmware/tools)
"""
import json
import struct
import unittest

import aimh_ble_protocol as p


def ecg_header(n=2, mask=0x03, invalid=0, last_off=8_000, version=1, ptype=p.TYPE_ECG):
    return p.DATA_HEADER.pack(version, ptype, 0, 0, 1, 0, last_off, n, mask, invalid)


class GoldenVectors(unittest.TestCase):
    def test_checked_in_file_matches_reference_encoder(self):
        on_disk = json.loads(p.GOLDEN_PATH.read_text(encoding="utf-8"))
        self.assertEqual(on_disk, json.loads(json.dumps(p.golden_vectors())))

    def test_every_vector_decodes_to_its_fields_and_reencodes_identically(self):
        for name, v in p.golden_vectors()["vectors"].items():
            with self.subTest(name):
                raw = bytes.fromhex(v["hex"])
                pkt = p.decode(raw)
                if isinstance(pkt, p.DataPacket):
                    again = p.encode_ecg(pkt) if pkt.type == p.TYPE_ECG else p.encode_gsr(pkt)
                    self.assertEqual(pkt.packet_seq, v["fields"]["packet_seq"])
                    self.assertEqual([list(s) for s in pkt.samples],
                                     [list(s) for s in v["fields"]["samples"]])
                elif isinstance(pkt, p.StatusPacket):
                    again = p.encode_status(pkt)
                else:
                    again = p.encode_device_info(pkt)
                    self.assertEqual(pkt.firmware_version, v["fields"]["firmware_version"])
                self.assertEqual(again, raw)

    def test_int24_extremes_sign_extend(self):
        raw = bytes.fromhex(p.golden_vectors()["vectors"]["ecg_int24_extremes"]["hex"])
        pkt = p.decode(raw)
        self.assertEqual(pkt.samples, [(p.INT24_MIN,), (p.INT24_MAX,)])
        self.assertEqual(pkt.packet_seq, 0xFFFFFFFF)
        self.assertEqual(pkt.first_sample_time_us, 0xFFFF_FFFF_FFFF)

    def test_sizes(self):
        self.assertEqual(p.DATA_HEADER.size, 28)
        self.assertEqual(p.STATUS.size, 44)
        self.assertEqual(p.DEVICE_INFO.size, 56)
        # 10 ECG samples x 2 channels is the largest default notification.
        self.assertEqual(p.DATA_HEADER.size + 10 * 6 + 3, p.MIN_ATT_MTU)


class Malformed(unittest.TestCase):
    def assertCode(self, raw, code):
        with self.assertRaises(p.DecodeError) as ctx:
            p.decode(raw)
        self.assertEqual(ctx.exception.code, code)

    def test_empty_and_one_byte(self):
        self.assertCode(b"", "TOO_SHORT")
        self.assertCode(b"\x01", "TOO_SHORT")

    def test_wrong_version(self):
        self.assertCode(ecg_header(version=2) + b"\0" * 12, "UNSUPPORTED_VERSION")

    def test_unknown_type(self):
        self.assertCode(bytes([1, 0x7F]) + b"\0" * 40, "UNKNOWN_TYPE")

    def test_truncated_header(self):
        self.assertCode(ecg_header()[:27], "TOO_SHORT")

    def test_sample_count_zero_and_above_limit(self):
        self.assertCode(ecg_header(n=0, last_off=0), "BAD_SAMPLE_COUNT")
        self.assertCode(ecg_header(n=17) + b"\0" * 17 * 6, "BAD_SAMPLE_COUNT")

    def test_channel_masks(self):
        self.assertCode(ecg_header(mask=0) + b"\0" * 6, "BAD_CHANNEL_MASK")
        self.assertCode(ecg_header(mask=0x04) + b"\0" * 6, "BAD_CHANNEL_MASK")
        gsr = p.DATA_HEADER.pack(1, p.TYPE_GSR, 0, 0, 0, 0, 10, 2, 0x03, 0)
        self.assertCode(gsr + b"\0" * 8, "BAD_CHANNEL_MASK")   # two GSR inputs at once

    def test_length_mismatch_short_and_long(self):
        good = ecg_header() + b"\0" * 12
        self.assertCode(good[:-1], "LENGTH_MISMATCH")
        self.assertCode(good + b"\0", "LENGTH_MISMATCH")

    def test_invalid_mask_beyond_sample_count(self):
        self.assertCode(ecg_header(invalid=0b100) + b"\0" * 12, "BAD_INVALID_MASK")

    def test_timestamp_rules(self):
        self.assertCode(ecg_header(n=2, last_off=0) + b"\0" * 12, "BAD_TIMESTAMP")
        self.assertCode(ecg_header(n=1, last_off=8_000) + b"\0" * 6, "BAD_TIMESTAMP")
        hdr = p.DATA_HEADER.pack(1, p.TYPE_GSR, 0, 0, 0, 0, 100, 2, 0x01, 0)
        self.assertCode(hdr + struct.pack("<hHhH", 1, 5, 2, 10), "BAD_TIMESTAMP")     # first != 0
        hdr = p.DATA_HEADER.pack(1, p.TYPE_GSR, 0, 0, 0, 0, 100, 3, 0x01, 0)
        self.assertCode(hdr + struct.pack("<hHhHhH", 1, 0, 2, 10, 3, 5), "BAD_TIMESTAMP")  # backwards
        hdr = p.DATA_HEADER.pack(1, p.TYPE_GSR, 0, 0, 0, 0, 999, 2, 0x01, 0)
        self.assertCode(hdr + struct.pack("<hHhH", 1, 0, 2, 10), "BAD_TIMESTAMP")     # header disagrees

    def test_fixed_length_packets(self):
        status = bytes.fromhex(p.golden_vectors()["vectors"]["status"]["hex"])
        self.assertCode(status[:-1], "LENGTH_MISMATCH")
        info = bytes.fromhex(p.golden_vectors()["vectors"]["device_info"]["hex"])
        self.assertCode(info + b"\0", "LENGTH_MISMATCH")


class Conversions(unittest.TestCase):
    def test_test_signal_amplitude_matches_datasheet(self):
        # +-VREF/2400 at gain 12 is +-1008.3 uV, i.e. +-41,943 counts.
        self.assertAlmostEqual(p.ecg_counts_to_microvolts(41_943, 2_420, 12), 1008.33, places=1)

    def test_gsr_counts_to_millivolts(self):
        self.assertEqual(p.gsr_counts_to_millivolts(8, 4_096), 1.0)


if __name__ == "__main__":
    unittest.main()
