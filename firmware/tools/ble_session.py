"""Analyse a BLE capture from tools/ble_capture.ps1, optionally against the serial log of the same run.

Usage: python ble_session.py <ble.log> [<serial.log>]

Every value is decoded with the reference codec (aimh_ble_protocol.py). Reported:
  - decode errors, DEVICE_INFO, and STATUS counters (the firmware's own view);
  - ECG and GSR packet continuity: packet_seq, sample indices, flags, invalid samples;
  - with a serial log: every BLE sample compared with the serial E/G line of the same
    index (ECG: drdy_index, ch2, ch1, status, drdy_us; GSR: seq, raw, t_us), and every
    serial sample inside the BLE window that never arrived over BLE.
The ECG samples are whatever the ADS1292R produced (internal test signal or electrodes);
nothing here judges physiological content.
"""
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import aimh_ble_protocol as P  # noqa: E402


def load_ble(path):
    out = {"info": None, "status": [], "ecg": [], "gsr": [], "errors": [], "notes": []}
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if line.startswith(">>>"):
            out["notes"].append(line)
            continue
        parts = line.split(" ")
        if len(parts) != 4 or parts[0] not in ("N", "R"):
            continue
        _, ms, tag, hx = parts
        try:
            pkt = P.decode(bytes.fromhex(hx))
        except P.DecodeError as e:
            out["errors"].append(f"{tag} at {ms} ms: {e}")
            continue
        expected = {"device_info": P.DeviceInfo, "status": P.StatusPacket}.get(tag, P.DataPacket)
        if not isinstance(pkt, expected) or (tag == "ecg" and pkt.type != P.TYPE_ECG) or (tag == "gsr" and pkt.type != P.TYPE_GSR):
            out["errors"].append(f"{tag} at {ms} ms: wrong packet type {type(pkt).__name__}")
            continue
        if tag == "device_info":
            out["info"] = pkt
        elif tag == "status":
            if parts[0] == "N":   # a read repeats the current report; only notifications count for continuity
                out["status"].append((int(ms), pkt))
        else:
            out[tag].append((int(ms), pkt))
    return out


def load_serial(path):
    ecg, gsr = {}, {}
    for line in open(path, encoding="utf-8", errors="replace"):
        f = line.strip().split(",")
        try:
            if f[0] == "E" and len(f) == 7:
                ecg[int(f[3])] = (int(f[2]), int(f[4], 16), int(f[5]), int(f[6]))   # drdy_us, status, ch1, ch2
            elif f[0] == "G" and len(f) == 5:
                gsr[int(f[1])] = (int(f[2]), int(f[3]))                           # t_us, raw
        except ValueError:
            pass
    return ecg, gsr


def continuity(packets, name):
    """Packet_seq and sample-index continuity inside each stream (seq 0 starts a stream)."""
    seq_gaps, index_gaps, lost = 0, 0, 0
    streams = 0
    for k, (_, p) in enumerate(packets):
        if p.packet_seq == 0 or k == 0:
            streams += 1
            continue
        prev = packets[k - 1][1]
        if p.packet_seq != prev.packet_seq + 1:
            seq_gaps += 1
        expected = prev.first_sample_index + len(prev.samples)
        if p.first_sample_index != expected:
            index_gaps += 1
            lost += max(0, p.first_sample_index - expected)
    n = sum(len(p.samples) for _, p in packets)
    flags = {}
    for _, p in packets:
        flags[p.flags] = flags.get(p.flags, 0) + 1
    invalid = sum(bin(p.invalid_mask).count("1") for _, p in packets)
    print(f"  {name}: {len(packets)} packets, {n} samples, {streams} stream(s), packet_seq gaps {seq_gaps}, "
          f"sample-index gaps {index_gaps} ({lost} samples), invalid samples {invalid}")
    print(f"  {name} flags: " + ", ".join(f"0x{f:04x} x{c}" for f, c in sorted(flags.items())))
    if len(packets) > 1:
        arrivals = [ms for ms, _ in packets]
        dt = [b - a for a, b in zip(arrivals, arrivals[1:])]
        print(f"  {name} arrival spacing at the laptop: median {sorted(dt)[len(dt) // 2]} ms, max {max(dt)} ms")
    return seq_gaps == 0 and index_gaps == 0, n


def compare_ecg(packets, serial):
    mism, compared, time_mism = 0, 0, 0
    seen = set()
    for _, p in packets:
        for i, s in enumerate(p.samples):
            idx = p.first_sample_index + i
            seen.add(idx)
            row = serial.get(idx)
            if row is None:
                continue
            drdy_us, status, ch1, ch2 = row
            compared += 1
            invalid = bool(p.invalid_mask >> i & 1)
            expected = (ch2, ch1) if p.channel_mask == 0x03 else (ch2,) if p.channel_mask == 0x01 else (ch1,)
            if s != expected or invalid != ((status >> 20) != 0xC):
                mism += 1
        first = serial.get(p.first_sample_index)
        last = serial.get(p.first_sample_index + len(p.samples) - 1)
        if first and last and (p.first_sample_time_us != first[0] or p.last_sample_offset_us != last[0] - first[0]):
            time_mism += 1
    lo, hi = min(seen), max(seen)
    missing = [i for i in range(lo, hi + 1) if i in serial and i not in seen]
    print(f"  ECG vs serial: {compared} samples compared, {mism} differ; {time_mism} packets with times "
          f"different from serial drdy_us; {len(missing)} serial samples inside indices {lo}-{hi} never arrived over BLE")
    return compared > 0 and mism == 0 and time_mism == 0 and not missing


def compare_gsr(packets, serial):
    mism, compared = 0, 0
    seen = set()
    for _, p in packets:
        t0 = p.first_sample_time_us
        for i, (raw, off) in enumerate(p.samples):
            idx = p.first_sample_index + i
            seen.add(idx)
            row = serial.get(idx)
            if row is None:
                continue
            compared += 1
            t_us, sraw = row
            if raw != sraw or abs((t0 + off) - t_us) >= P.GSR_TIME_UNIT_US:
                mism += 1
    lo, hi = min(seen), max(seen)
    missing = [i for i in range(lo, hi + 1) if i in serial and i not in seen]
    print(f"  GSR vs serial: {compared} samples compared, {mism} differ (raw or time beyond the 10 us unit); "
          f"{len(missing)} serial samples inside indices {lo}-{hi} never arrived over BLE")
    return compared > 0 and mism == 0 and not missing


def main():
    ble = load_ble(sys.argv[1])
    ok = True
    print("BLE capture:", sys.argv[1])
    for n in ble["notes"]:
        if "found" in n or "connected" in n or "PDU" in n or "subscribe" in n or "CONTROL" in n or "ERROR" in n:
            print("  " + n)
    print(f"  decode errors: {len(ble['errors'])}")
    for e in ble["errors"][:10]:
        print("    " + e)
    ok &= not ble["errors"]
    if ble["info"]:
        i = ble["info"]
        print(f"  DEVICE_INFO: fw '{i.firmware_version}', ECG {i.ecg_rate_centihz / 100:g} Hz, gains ch2 {i.ecg_ch2_gain} "
              f"ch1 {i.ecg_ch1_gain}, VREF {i.ecg_vref_mv} mV, GSR {i.gsr_rate_hz} Hz FSR {i.gsr_fsr_mv} mV "
              f"AIN{i.gsr_ads1115_input} @0x{i.gsr_ads1115_address:02X}, registers {i.ads1292r_registers.hex()}, "
              f"{i.ecg_samples_per_packet}/{i.gsr_samples_per_packet} samples per packet")
    if ble["status"]:
        st = [s for _, s in ble["status"]]
        seqs = [s.status_seq for s in st]
        gaps = sum(1 for a, b in zip(seqs, seqs[1:]) if b != a + 1)
        last = st[-1]
        print(f"  STATUS: {len(st)} reports, status_seq gaps {gaps}; last: ecg_frames {last.ecg_frames}, "
              f"ecg_missed {last.ecg_missed}, ecg_bad_status {last.ecg_bad_status}, gsr_samples {last.gsr_samples}, "
              f"gsr_timeouts {last.gsr_timeouts}, ble_packets_dropped {last.ble_packets_dropped}, "
              f"att_mtu {last.att_mtu}, control_rejected {last.control_rejected}, flags 0x{last.status_flags:03x}")
        print(f"  STATUS maxima: ecg_missed {max(s.ecg_missed for s in st)}, ecg_bad_status {max(s.ecg_bad_status for s in st)}, "
              f"ble_packets_dropped {max(s.ble_packets_dropped for s in st)}, att_mtu {sorted({s.att_mtu for s in st})}")
        ok &= max(s.ecg_missed for s in st) == 0 and max(s.ecg_bad_status for s in st) == 0
        ok &= max(s.ble_packets_dropped for s in st) == 0
    if ble["ecg"]:
        c, _ = continuity(ble["ecg"], "ECG")
        ok &= c
    if ble["gsr"]:
        c, _ = continuity(ble["gsr"], "GSR")
        ok &= c
    if len(sys.argv) > 2:
        s_ecg, s_gsr = load_serial(sys.argv[2])
        print(f"Serial log: {sys.argv[2]} ({len(s_ecg)} E lines, {len(s_gsr)} G lines)")
        if ble["ecg"]:
            ok &= compare_ecg(ble["ecg"], s_ecg)
        if ble["gsr"]:
            ok &= compare_gsr(ble["gsr"], s_gsr)
    print("RESULT:", "PASS" if ok else "FAIL")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
