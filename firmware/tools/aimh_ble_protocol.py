"""Reference encoder/decoder for the AIMH BLE protocol, version 1 (stdlib only).

The normative description is ../protocol/AIMH_BLE_PROTOCOL_v1.md. This module is
its executable reference: `python aimh_ble_protocol.py --write-golden` writes
../protocol/golden_vectors_v1.json, and the firmware encoder and the Mindpulse
Android decoder are both checked against those bytes.

All multi-byte fields are little-endian. Raw ADC counts are carried unchanged;
conversion factors come from the DEVICE_INFO characteristic. Nothing here
creates or interprets physiology.
"""
from __future__ import annotations

import json
import pathlib
import struct
import sys
from dataclasses import asdict, dataclass, field

PROTOCOL_VERSION = 1

UUID_BASE_SUFFIX = "-a512-410a-b948-c2e51a5ed046"
SERVICE_UUID = "28aa0001" + UUID_BASE_SUFFIX
DEVICE_INFO_UUID = "28aa0002" + UUID_BASE_SUFFIX
STATUS_UUID = "28aa0003" + UUID_BASE_SUFFIX
ECG_DATA_UUID = "28aa0004" + UUID_BASE_SUFFIX
GSR_DATA_UUID = "28aa0005" + UUID_BASE_SUFFIX
CONTROL_UUID = "28aa0006" + UUID_BASE_SUFFIX

TYPE_ECG = 0x01
TYPE_GSR = 0x02
TYPE_STATUS = 0x03
TYPE_DEVICE_INFO = 0x04

# Data-packet flags (u16).
FLAG_TEST_SIGNAL = 1 << 0            # ECG samples are the ADS1292R internal test signal
FLAG_RESPIRATION_UNVERIFIED = 1 << 1  # ch1 (respiration path) is present and NOT verified
FLAG_LEAD_OFF_NOT_MONITORED = 1 << 2  # LOFF_SENS = 0: electrode contact is not checked
FLAG_GAP_BEFORE = 1 << 3              # firmware saw lost samples right before this packet
FLAG_GSR_UNVALIDATED = 1 << 4         # GSR transfer function / response not validated

# STATUS flags (u16).
STATUS_ADS1292R_READY = 1 << 0
STATUS_ECG_STREAMING = 1 << 1
STATUS_TEST_SIGNAL = 1 << 2
STATUS_ADS1115_READY = 1 << 3
STATUS_GSR_STREAMING = 1 << 4
STATUS_DRDY_TIMEOUT = 1 << 5
STATUS_LEAD_OFF_NOT_MONITORED = 1 << 6
STATUS_RESPIRATION_UNVERIFIED = 1 << 7
STATUS_GSR_UNVALIDATED = 1 << 8
STATUS_MTU_TOO_SMALL = 1 << 9

# CONTROL opcodes (one byte written to the control characteristic).
OP_INIT_ADS1292R = 0x01
OP_START_ECG = 0x02
OP_START_GSR = 0x03
OP_STOP_ALL = 0x04
OP_TEST_SIGNAL_ON = 0x05
OP_TEST_SIGNAL_OFF = 0x06

DATA_HEADER = struct.Struct("<BBHIIQIBBH")      # 28 bytes
STATUS = struct.Struct("<BBHIQIIIIIIHH")        # 44 bytes
DEVICE_INFO = struct.Struct("<BBHHBBHHHBB6sBB32s")  # 56 bytes
MAX_SAMPLES_PER_PACKET = 16
ECG_CHANNEL_MASK_ALLOWED = 0x03   # bit0 = ECG (ADS1292R ch2), bit1 = ch1 respiration path
GSR_TIME_UNIT_US = 10
MIN_ATT_MTU = 91                  # largest default packet (ECG, 10 samples x 2 ch) + 3
INT24_MIN, INT24_MAX = -(1 << 23), (1 << 23) - 1


class DecodeError(ValueError):
    """A packet that must be rejected. `code` is one of the codes in the spec."""

    def __init__(self, code: str, detail: str = ""):
        super().__init__(f"{code}: {detail}" if detail else code)
        self.code = code


@dataclass
class DataPacket:
    type: int
    flags: int
    packet_seq: int
    first_sample_index: int
    first_sample_time_us: int
    last_sample_offset_us: int
    channel_mask: int
    invalid_mask: int
    # ECG: samples[i] = tuple of channel values in channel-bit order.
    # GSR: samples[i] = (raw_counts, offset_us)
    samples: list = field(default_factory=list)


@dataclass
class StatusPacket:
    status_flags: int
    status_seq: int
    device_time_us: int
    ecg_frames: int
    ecg_missed: int
    ecg_bad_status: int
    gsr_samples: int
    gsr_timeouts: int
    ble_packets_dropped: int
    att_mtu: int
    control_rejected: int


@dataclass
class DeviceInfo:
    ecg_rate_centihz: int
    ecg_ch2_gain: int
    ecg_ch1_gain: int
    ecg_vref_mv: int
    gsr_fsr_mv: int
    gsr_rate_hz: int
    gsr_ads1115_input: int
    gsr_ads1115_address: int
    ads1292r_registers: bytes   # CONFIG1, CONFIG2, CH1SET, CH2SET, RESP1, RESP2
    ecg_samples_per_packet: int
    gsr_samples_per_packet: int
    firmware_version: str


def _channels(mask: int) -> list[int]:
    return [b for b in range(8) if mask >> b & 1]


def _int24_le(v: int) -> bytes:
    if not INT24_MIN <= v <= INT24_MAX:
        raise ValueError(f"int24 out of range: {v}")
    return (v & 0xFFFFFF).to_bytes(3, "little")


def _read_int24_le(b: bytes, off: int) -> int:
    u = int.from_bytes(b[off:off + 3], "little")
    return u - (1 << 24) if u & 0x800000 else u


def encode_ecg(p: DataPacket) -> bytes:
    ch = _channels(p.channel_mask)
    out = bytearray(DATA_HEADER.pack(PROTOCOL_VERSION, TYPE_ECG, p.flags, p.packet_seq,
                                     p.first_sample_index, p.first_sample_time_us,
                                     p.last_sample_offset_us, len(p.samples), p.channel_mask,
                                     p.invalid_mask))
    for s in p.samples:
        if len(s) != len(ch):
            raise ValueError("sample has wrong channel count")
        for v in s:
            out += _int24_le(v)
    return bytes(out)


def encode_gsr(p: DataPacket) -> bytes:
    out = bytearray(DATA_HEADER.pack(PROTOCOL_VERSION, TYPE_GSR, p.flags, p.packet_seq,
                                     p.first_sample_index, p.first_sample_time_us,
                                     p.last_sample_offset_us, len(p.samples), p.channel_mask,
                                     p.invalid_mask))
    for raw, offset_us in p.samples:
        if offset_us % GSR_TIME_UNIT_US:
            raise ValueError("GSR offsets are carried in 10 us units")
        out += struct.pack("<hH", raw, offset_us // GSR_TIME_UNIT_US)
    return bytes(out)


def encode_status(s: StatusPacket) -> bytes:
    return STATUS.pack(PROTOCOL_VERSION, TYPE_STATUS, s.status_flags, s.status_seq,
                       s.device_time_us, s.ecg_frames, s.ecg_missed, s.ecg_bad_status,
                       s.gsr_samples, s.gsr_timeouts, s.ble_packets_dropped, s.att_mtu,
                       s.control_rejected)


def encode_device_info(d: DeviceInfo) -> bytes:
    fw = d.firmware_version.encode("ascii")
    if len(fw) > 32:
        raise ValueError("firmware version longer than 32 bytes")
    return DEVICE_INFO.pack(PROTOCOL_VERSION, TYPE_DEVICE_INFO, 0, d.ecg_rate_centihz,
                            d.ecg_ch2_gain, d.ecg_ch1_gain, d.ecg_vref_mv, d.gsr_fsr_mv,
                            d.gsr_rate_hz, d.gsr_ads1115_input, d.gsr_ads1115_address,
                            bytes(d.ads1292r_registers), d.ecg_samples_per_packet,
                            d.gsr_samples_per_packet, fw.ljust(32, b"\0"))


def decode(b: bytes):
    """Decode one characteristic value. Raises DecodeError with a spec code."""
    if len(b) < 2:
        raise DecodeError("TOO_SHORT", f"{len(b)} bytes")
    if b[0] != PROTOCOL_VERSION:
        raise DecodeError("UNSUPPORTED_VERSION", str(b[0]))
    t = b[1]
    if t == TYPE_STATUS:
        if len(b) != STATUS.size:
            raise DecodeError("LENGTH_MISMATCH", f"STATUS needs {STATUS.size}, got {len(b)}")
        f = STATUS.unpack(b)
        return StatusPacket(*f[2:])
    if t == TYPE_DEVICE_INFO:
        if len(b) != DEVICE_INFO.size:
            raise DecodeError("LENGTH_MISMATCH", f"DEVICE_INFO needs {DEVICE_INFO.size}, got {len(b)}")
        f = DEVICE_INFO.unpack(b)
        fw = f[14].split(b"\0")[0]
        if any(c < 0x20 or c > 0x7E for c in fw):
            raise DecodeError("BAD_FIELD", "firmware version is not printable ASCII")
        fw_text = fw.decode("ascii")
        return DeviceInfo(f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], f[13],
                          fw_text)
    if t not in (TYPE_ECG, TYPE_GSR):
        raise DecodeError("UNKNOWN_TYPE", hex(t))
    if len(b) < DATA_HEADER.size:
        raise DecodeError("TOO_SHORT", f"data header needs {DATA_HEADER.size}, got {len(b)}")
    (_, _, flags, seq, first_idx, t0, last_off, n, mask, invalid) = DATA_HEADER.unpack_from(b)
    if not 1 <= n <= MAX_SAMPLES_PER_PACKET:
        raise DecodeError("BAD_SAMPLE_COUNT", str(n))
    if t == TYPE_ECG:
        if mask == 0 or mask & ~ECG_CHANNEL_MASK_ALLOWED:
            raise DecodeError("BAD_CHANNEL_MASK", hex(mask))
        per = 3 * len(_channels(mask))
    else:
        if mask == 0 or mask & ~0x0F or mask & (mask - 1):
            raise DecodeError("BAD_CHANNEL_MASK", hex(mask))
        per = 4
    if len(b) != DATA_HEADER.size + n * per:
        raise DecodeError("LENGTH_MISMATCH",
                          f"{n} samples need {DATA_HEADER.size + n * per}, got {len(b)}")
    if invalid >> n:
        raise DecodeError("BAD_INVALID_MASK", hex(invalid))
    if (n == 1) != (last_off == 0):
        raise DecodeError("BAD_TIMESTAMP", f"last_sample_offset_us={last_off} with {n} samples")
    samples = []
    off = DATA_HEADER.size
    if t == TYPE_ECG:
        k = len(_channels(mask))
        for _ in range(n):
            samples.append(tuple(_read_int24_le(b, off + 3 * c) for c in range(k)))
            off += per
    else:
        prev = -1
        for i in range(n):
            raw, units = struct.unpack_from("<hH", b, off)
            off += 4
            us = units * GSR_TIME_UNIT_US
            if (i == 0 and us != 0) or us < prev:
                raise DecodeError("BAD_TIMESTAMP", f"GSR offset {us} us at sample {i}")
            prev = us
            samples.append((raw, us))
        if samples[-1][1] != last_off:
            raise DecodeError("BAD_TIMESTAMP", "last GSR offset differs from header")
    return DataPacket(t, flags, seq, first_idx, t0, last_off, mask, invalid, samples)


def ecg_counts_to_microvolts(counts: int, vref_mv: int, gain: int) -> float:
    """Input-referred voltage of an ADS1292R count (datasheet transfer function)."""
    return counts * vref_mv * 1000.0 / INT24_MAX / gain


def gsr_counts_to_millivolts(counts: int, fsr_mv: int) -> float:
    """Voltage at the ADS1115 input. NOT skin conductance: the module's transfer
    function is unknown (GSR_UNVALIDATED)."""
    return counts * fsr_mv / 32768.0


def golden_vectors() -> dict:
    """Fixed packets whose bytes every implementation must reproduce exactly."""
    ecg = DataPacket(TYPE_ECG, FLAG_TEST_SIGNAL | FLAG_RESPIRATION_UNVERIFIED
                     | FLAG_LEAD_OFF_NOT_MONITORED, 5, 1201, 38_110_034, 8_020, 0x03, 0x0002,
                     [(40_668, -1_724), (0, 0)])
    ecg_extremes = DataPacket(TYPE_ECG, FLAG_LEAD_OFF_NOT_MONITORED | FLAG_GAP_BEFORE,
                              4_294_967_295, 1, 0xFFFF_FFFF_FFFF, 8_000, 0x01, 0,
                              [(INT24_MIN,), (INT24_MAX,)])
    gsr = DataPacket(TYPE_GSR, FLAG_GSR_UNVALIDATED, 3, 30, 5_005_629, 9_300, 0x01, 0,
                     [(-3, 0), (360, 9_300)])
    status = StatusPacket(STATUS_ADS1292R_READY | STATUS_ECG_STREAMING | STATUS_ADS1115_READY
                          | STATUS_GSR_STREAMING | STATUS_LEAD_OFF_NOT_MONITORED
                          | STATUS_RESPIRATION_UNVERIFIED | STATUS_GSR_UNVALIDATED,
                          60, 64_489_000, 7_484, 0, 0, 6_332, 0, 0, 185, 0)
    info = DeviceInfo(12_500, 12, 4, 2_420, 4_096, 128, 0, 0x48,
                      bytes([0x00, 0xA0, 0x40, 0x60, 0xF2, 0x03]), 10, 10,
                      "aimh-esp32s3-acq 0.2.0-ble")
    return {
        "protocol_version": PROTOCOL_VERSION,
        "note": "Generated by tools/aimh_ble_protocol.py. Every encoder must produce these "
                "bytes exactly and every decoder must recover these fields.",
        "vectors": {
            "ecg_two_channels_test_signal": {"hex": encode_ecg(ecg).hex(), "fields": asdict(ecg)},
            "ecg_int24_extremes": {"hex": encode_ecg(ecg_extremes).hex(),
                                   "fields": asdict(ecg_extremes)},
            "gsr_two_samples": {"hex": encode_gsr(gsr).hex(), "fields": asdict(gsr)},
            "status": {"hex": encode_status(status).hex(), "fields": asdict(status)},
            "device_info": {"hex": encode_device_info(info).hex(),
                            "fields": {**asdict(info),
                                       "ads1292r_registers": info.ads1292r_registers.hex()}},
        },
    }


GOLDEN_PATH = pathlib.Path(__file__).resolve().parent.parent / "protocol" / "golden_vectors_v1.json"


def _random_packet(rng):
    kind = rng.choice(["ecg", "gsr", "status", "info"])
    if kind == "ecg":
        mask = rng.choice([0x01, 0x02, 0x03])
        n = rng.randint(1, MAX_SAMPLES_PER_PACKET)
        k = len(_channels(mask))
        samples = [tuple(rng.randint(INT24_MIN, INT24_MAX) for _ in range(k)) for _ in range(n)]
        p = DataPacket(TYPE_ECG, rng.randint(0, 0x1F), rng.randint(0, 2**32 - 1), rng.randint(0, 2**32 - 1),
                       rng.randint(0, 2**64 - 1), 0 if n == 1 else rng.randint(1, 2**32 - 1), mask,
                       rng.randint(0, 2**n - 1), samples)
        return encode_ecg(p)
    if kind == "gsr":
        n = rng.randint(1, MAX_SAMPLES_PER_PACKET)
        offs = [0]
        for _ in range(n - 1):
            offs.append(offs[-1] + 10 * rng.randint(1, 1500))
        p = DataPacket(TYPE_GSR, rng.randint(0, 0x1F), rng.randint(0, 2**32 - 1), rng.randint(0, 2**32 - 1),
                       rng.randint(0, 2**64 - 1), offs[-1], 1 << rng.randint(0, 3), 0,
                       [(rng.randint(-32768, 32767), o) for o in offs])
        return encode_gsr(p)
    if kind == "status":
        return encode_status(StatusPacket(rng.randint(0, 0x3FF), *(rng.randint(0, 2**32 - 1) for _ in range(1)),
                                          rng.randint(0, 2**64 - 1), *(rng.randint(0, 2**32 - 1) for _ in range(6)),
                                          rng.randint(0, 0xFFFF), rng.randint(0, 0xFFFF)))
    version = "".join(rng.choice("abcdefghijklmnopqrstuvwxyz0123456789 .-") for _ in range(rng.randint(0, 32)))
    return encode_device_info(DeviceInfo(rng.randint(0, 0xFFFF), rng.randint(0, 255), rng.randint(0, 255),
                                         rng.randint(0, 0xFFFF), rng.randint(0, 0xFFFF), rng.randint(0, 0xFFFF),
                                         rng.randint(0, 3), rng.randint(0, 255),
                                         bytes(rng.randint(0, 255) for _ in range(6)),
                                         rng.randint(0, 255), rng.randint(0, 255), version))


def _mutate(raw: bytes, rng) -> bytes:
    b = bytearray(raw)
    how = rng.choice(["truncate", "extend", "flip", "version", "type", "count", "mask"])
    if how == "truncate":
        return bytes(b[:rng.randint(0, len(b) - 1)])
    if how == "extend":
        return bytes(b + bytes(rng.randint(0, 255) for _ in range(rng.randint(1, 8))))
    if how == "version":
        b[0] = rng.choice([0, 2, 255])
    elif how == "type":
        b[1] = rng.choice([0, 5, 0x7F, 255])
    elif how == "count" and len(b) > 24:
        b[24] = rng.randint(0, 255)
    elif how == "mask" and len(b) > 25:
        b[25] = rng.randint(0, 255)
    else:
        i = rng.randrange(len(b))
        b[i] ^= 1 << rng.randint(0, 7)
    return bytes(b)


def describe(raw: bytes) -> str:
    """Canonical one-line decode result, compared field by field across implementations."""
    try:
        p = decode(raw)
    except DecodeError as exc:
        return f"ERR {exc.code}"
    if isinstance(p, DataPacket):
        if p.type == TYPE_ECG:
            body = ";".join(",".join(str(v) for v in s) for s in p.samples)
        else:
            body = ";".join(f"{r},{o}" for r, o in p.samples)
        kind = "ECG" if p.type == TYPE_ECG else "GSR"
        return (f"{kind} {p.flags} {p.packet_seq} {p.first_sample_index} {p.first_sample_time_us} "
                f"{p.last_sample_offset_us} {p.channel_mask} {p.invalid_mask} {body}")
    if isinstance(p, StatusPacket):
        return "STATUS " + " ".join(str(v) for v in asdict(p).values())
    d = asdict(p)
    d["ads1292r_registers"] = d["ads1292r_registers"].hex()
    return "INFO " + "|".join(str(v) for v in d.values())


def cross_check_vectors(seed: int = 20261026, n_valid: int = 300, n_mutated: int = 300) -> list[str]:
    """Lines 'hex<TAB>expected description' for decoder cross-checks in other languages."""
    import random
    rng = random.Random(seed)
    valid = [_random_packet(rng) for _ in range(n_valid)]
    mutated = [_mutate(rng.choice(valid), rng) for _ in range(n_mutated)]
    return [f"{raw.hex()}\t{describe(raw)}" for raw in valid + mutated]


if __name__ == "__main__":
    text = json.dumps(golden_vectors(), indent=2) + "\n"
    if "--write-golden" in sys.argv:
        GOLDEN_PATH.parent.mkdir(parents=True, exist_ok=True)
        GOLDEN_PATH.write_text(text, encoding="utf-8")
        print(f"wrote {GOLDEN_PATH}")
    elif "--write-cross-check" in sys.argv:
        out = pathlib.Path(sys.argv[sys.argv.index("--write-cross-check") + 1])
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text("\n".join(cross_check_vectors()) + "\n", encoding="utf-8")
        print(f"wrote {out}")
    else:
        print(text)
