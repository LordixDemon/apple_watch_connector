"""
Stdlib-only L2CAP signaling (SIG CID 0x0005 + Apple BT_CL CID 0x003a) and
RFC 7296 IKEv2 cleartext-envelope decoder for Apple .pklg HCI captures.

Never logs or prints secret material (LTKs, IRKs, DHKeys, PINs, nonces, raw
IKE/ESP ciphertext, or raw OOBK bytes) -- only structural metadata.
"""

from __future__ import annotations

import struct
import sys
from typing import Iterable

from pklg import records

SIG_CMDS = {
    0x01: "COMMAND_REJECT_RSP",
    0x06: "DISCONNECTION_REQ",
    0x07: "DISCONNECTION_RSP",
    0x12: "CONN_PARAM_UPDATE_REQ",
    0x13: "CONN_PARAM_UPDATE_RSP",
    0x14: "LE_CREDIT_BASED_CONNECTION_REQ",
    0x15: "LE_CREDIT_BASED_CONNECTION_RSP",
    0x16: "LE_FLOW_CONTROL_CREDIT_IND",
    0x17: "CREDIT_BASED_CONNECTION_REQ",
    0x18: "CREDIT_BASED_CONNECTION_RSP",
}

IKE_EXCHANGE_TYPES = {
    34: "IKE_SA_INIT",
    35: "IKE_AUTH",
    36: "CREATE_CHILD_SA",
    37: "INFORMATIONAL",
}

IKE_PAYLOAD_TYPES = {
    0: "NONE",
    33: "SA",
    34: "KE",
    35: "IDi",
    36: "IDr",
    37: "CERT",
    38: "CERTREQ",
    39: "AUTH",
    40: "NONCE",
    41: "NOTIFY",
    42: "DELETE",
    43: "VENDOR_ID",
    44: "TSi",
    45: "TSr",
    46: "SK",
    47: "CP",
    48: "EAP",
    53: "SKF",
}


def iter_l2cap_pdus(path: str) -> Iterable[tuple[int, float, str, int, int, bytes]]:
    """Yield (rec_idx, ts, direction, handle, cid, pdu) from a .pklg file."""
    buf: dict[tuple[int, int], tuple[int, int, bytearray]] = {}
    for rec_idx, (ts, t, p) in enumerate(records(path)):
        if t not in (2, 3) or len(p) < 4:
            continue
        hf, ln = struct.unpack("<HH", p[:4])
        handle = hf & 0x0FFF
        pb = (hf >> 12) & 3
        body = p[4 : 4 + ln]
        if pb in (0, 2):
            if len(body) < 4:
                continue
            l2len, cid = struct.unpack("<HH", body[:4])
            pdu = body[4:]
            if len(pdu) < l2len:
                buf[(handle, t)] = (cid, l2len, bytearray(pdu))
                continue
            pdu = pdu[:l2len]
        else:
            if (handle, t) not in buf:
                continue
            cid, l2len, b = buf[(handle, t)]
            b += body
            if len(b) < l2len:
                continue
            pdu = bytes(b[:l2len])
            del buf[(handle, t)]
        direction = "TX" if t == 2 else "RX"
        yield rec_idx, ts, direction, handle, cid, pdu


def decode_l2cap_signaling_channels(
    l2cap_pdus: Iterable[tuple[int, str, int, int, bytes]],
) -> tuple[list[dict], list[tuple[int, str, int, str]]]:
    """
    Decode Bluetooth SIG LE CoC signaling on CID 0x0005 (0x14/0x15, 0x17/0x18,
    0x16, 0x06/0x07) from (rec_idx, direction, handle, cid, pdu) tuples.
    """
    pending_reqs: dict[tuple[int, str, int], dict] = {}
    channels: list[dict] = []
    events: list[tuple[int, str, int, str]] = []

    def other_dir(d: str) -> str:
        return "RX" if d == "TX" else "TX"

    for rec_idx, direction, handle, cid, pdu in l2cap_pdus:
        if cid != 0x0005:
            continue
        offset = 0
        while offset + 4 <= len(pdu):
            code, ident, dlen = struct.unpack_from("<BBH", pdu, offset)
            offset += 4
            if offset + dlen > len(pdu):
                events.append((rec_idx, direction, handle, f"TRUNCATED_CMD code=0x{code:02x}"))
                break
            data = pdu[offset : offset + dlen]
            offset += dlen

            if code == 0x14 and dlen >= 10:
                spsm, scid, mtu, mps, credits = struct.unpack_from("<HHHHH", data, 0)
                pending_reqs[(handle, direction, ident)] = {
                    "req_rec": rec_idx,
                    "initiator_dir": direction,
                    "spsm": spsm,
                    "scid": scid,
                    "req_mtu": mtu,
                    "req_mps": mps,
                }
                events.append((
                    rec_idx, direction, handle,
                    f"LE_COC_REQ id={ident} spsm=0x{spsm:04x} scid=0x{scid:04x} mtu={mtu} mps={mps} credits={credits}",
                ))
            elif code == 0x15 and dlen >= 10:
                dcid, mtu, mps, credits, result = struct.unpack_from("<HHHHH", data, 0)
                req = pending_reqs.pop((handle, other_dir(direction), ident), None)
                events.append((
                    rec_idx, direction, handle,
                    f"LE_COC_RSP id={ident} dcid=0x{dcid:04x} mtu={mtu} mps={mps} credits={credits} result=0x{result:04x}",
                ))
                if result == 0x0000 and dcid != 0:
                    channels.append({
                        "kind": "SIG_LE_COC",
                        "handle": handle,
                        "spsm": req["spsm"] if req else None,
                        "initiator_dir": req["initiator_dir"] if req else other_dir(direction),
                        "initiator_rx_cid": req["scid"] if req else None,
                        "responder_rx_cid": dcid,
                        "req_rec": req["req_rec"] if req else None,
                        "open_rec": rec_idx,
                        "close_rec": None,
                        "mtu_init": req["req_mtu"] if req else None,
                        "mtu_resp": mtu,
                        "mps_init": req["req_mps"] if req else None,
                        "mps_resp": mps,
                    })
            elif code == 0x17 and dlen >= 10 and (dlen - 8) % 2 == 0:
                spsm, mtu, mps, credits = struct.unpack_from("<HHHH", data, 0)
                scids = list(struct.unpack_from(f"<{(dlen - 8) // 2}H", data, 8))
                pending_reqs[(handle, direction, ident)] = {
                    "req_rec": rec_idx,
                    "initiator_dir": direction,
                    "spsm": spsm,
                    "scids": scids,
                    "req_mtu": mtu,
                    "req_mps": mps,
                }
                events.append((
                    rec_idx, direction, handle,
                    f"ENH_COC_REQ id={ident} spsm=0x{spsm:04x} scids={[hex(c) for c in scids]}",
                ))
            elif code == 0x18 and dlen >= 8 and (dlen - 8) % 2 == 0:
                mtu, mps, credits, result = struct.unpack_from("<HHHH", data, 0)
                dcids = list(struct.unpack_from(f"<{(dlen - 8) // 2}H", data, 8))
                req = pending_reqs.pop((handle, other_dir(direction), ident), None)
                events.append((
                    rec_idx, direction, handle,
                    f"ENH_COC_RSP id={ident} dcids={[hex(c) for c in dcids]} result=0x{result:04x}",
                ))
                scids = req["scids"] if req else [None] * len(dcids)
                for scid, dcid in zip(scids, dcids):
                    if dcid != 0:
                        channels.append({
                            "kind": "SIG_ENH_COC",
                            "handle": handle,
                            "spsm": req["spsm"] if req else None,
                            "initiator_dir": req["initiator_dir"] if req else other_dir(direction),
                            "initiator_rx_cid": scid,
                            "responder_rx_cid": dcid,
                            "req_rec": req["req_rec"] if req else None,
                            "open_rec": rec_idx,
                            "close_rec": None,
                            "mtu_init": req["req_mtu"] if req else None,
                            "mtu_resp": mtu,
                            "mps_init": req["req_mps"] if req else None,
                            "mps_resp": mps,
                        })
            elif code in (0x06, 0x07) and dlen >= 4:
                dcid, scid = struct.unpack_from("<HH", data, 0)
                events.append((rec_idx, direction, handle, f"{SIG_CMDS[code]} dcid=0x{dcid:04x} scid=0x{scid:04x}"))
                if code == 0x07:
                    for ch in reversed(channels):
                        if ch["handle"] == handle and ch["close_rec"] is None:
                            cids = {ch["initiator_rx_cid"], ch["responder_rx_cid"]}
                            if {dcid, scid} == cids:
                                ch["close_rec"] = rec_idx
                                break
            else:
                events.append((rec_idx, direction, handle, f"{SIG_CMDS.get(code, f'CMD_0x{code:02x}')} dlen={dlen}"))
    return channels, events


def decode_btcl_pipe_channels(
    l2cap_pdus: Iterable[tuple[int, str, int, int, bytes]],
) -> list[dict]:
    """
    Decode Apple BT_CL / CBScalablePipe multiplexer signaling on CID 0x003a.
    Opcodes observed:
      0x01 / 0x05: register service (svc_id, service_type, name, flags)
      0x02: COMMON_SERVICES accept (svc_id)
      0x03: initiator assigns RX CID (2B LE) + flow id for svc_id
      0x04: peer assigns TX CID (2B LE) for svc_id
      0x06 / 0x07: close svc_id
      0x09: VERSION_INFO
      0x90 / 0x70 / 0x71 / 0x72: BT_CL capability / link-latency / airtime control
    """
    services: dict[tuple[int, int], dict] = {}
    for rec_idx, direction, handle, cid, pdu in l2cap_pdus:
        if cid != 0x003A or len(pdu) < 3:
            continue
        op = pdu[0]
        if op in (0x01, 0x05) and len(pdu) >= 9:
            svc_off = 3 if op == 0x05 else 5
            type_off = 5 if op == 0x05 else 7
            nlen_off = 6 if op == 0x05 else 8
            name_off = 7 if op == 0x05 else 9
            svc_id = struct.unpack_from("<H", pdu, svc_off)[0]
            svc_type = pdu[type_off]
            name_len = pdu[nlen_off]
            raw_name = pdu[name_off : name_off + name_len]
            name = raw_name.rstrip(b"\x00").decode("utf-8", "replace")
            flags_off = name_off + name_len
            svc_flags = pdu[flags_off] if flags_off < len(pdu) else None
            services[(handle, svc_id)] = {
                "kind": "APPLE_BT_CL_0x003A",
                "handle": handle,
                "svc_id": svc_id,
                "service_type": svc_type,
                "flags": svc_flags,
                "initiator_dir": direction,
                "reg_opcode": op,
                "name": name,
                "raw_name_len": name_len,
                "null_terminated": raw_name.endswith(b"\x00"),
                "reg_rec": rec_idx,
                "accept_dir": None,
                "rx_cid": None,
                "tx_cid": None,
                "open_rec": None,
                "close_rec": None,
            }
        elif op == 0x02 and len(pdu) >= 6:
            count = pdu[3]
            for i in range(count):
                off = 4 + 2 * i
                if off + 2 <= len(pdu):
                    svc_id = struct.unpack_from("<H", pdu, off)[0]
                    st = services.get((handle, svc_id))
                    if st is not None:
                        st["accept_dir"] = direction
        elif op == 0x03 and len(pdu) >= 7:
            rx_cid, svc_id = struct.unpack_from("<HH", pdu, 3)
            st = services.get((handle, svc_id))
            if st is not None:
                st["rx_cid"] = rx_cid
        elif op == 0x04 and len(pdu) >= 8:
            svc_id, tx_cid = struct.unpack_from("<HH", pdu, 4)
            st = services.get((handle, svc_id))
            if st is not None:
                st["tx_cid"] = tx_cid
                st["open_rec"] = rec_idx
        elif op == 0x07 and len(pdu) >= 5:
            svc_id = struct.unpack_from("<H", pdu, 3)[0]
            st = services.get((handle, svc_id))
            if st is not None and st["close_rec"] is None:
                st["close_rec"] = rec_idx
    return list(services.values())


def decode_btcl_control_events(
    l2cap_pdus: Iterable[tuple[int, str, int, int, bytes]],
) -> list[dict]:
    """Return non-secret BT_CL 0x003a control events (0x09 version, 0x90, 0x70..0x72)."""
    events: list[dict] = []
    for rec_idx, direction, handle, cid, pdu in l2cap_pdus:
        if cid != 0x003A or len(pdu) < 3:
            continue
        op = pdu[0]
        if op == 0x09 and len(pdu) >= 7:
            ver = pdu[2]
            feat = struct.unpack_from("<I", pdu, 3)[0]
            events.append({
                "rec": rec_idx,
                "dir": direction,
                "handle": handle,
                "op": op,
                "kind": f"VERSION_INFO(ver={ver}, feat=0x{feat:08x}, raw_len={len(pdu)})",
            })
        elif op in (0x90, 0x70, 0x71, 0x72):
            events.append({
                "rec": rec_idx,
                "dir": direction,
                "handle": handle,
                "op": op,
                "kind": f"CTRL_0x{op:02x}(len={len(pdu)})",
            })
    return events


def summarize_clink_opack_tlv8(
    l2cap_pdus: Iterable[tuple[int, str, int, int, bytes]],
    clink_cids: set[int],
) -> list[dict]:
    """
    Summarize CLink ERTM I-frame OPACK + HAP/HomeKit TLV8 structural schema
    (keys, TLV tags, and lengths only -- never prints secret byte values).
    """
    TLV_TAGS = {
        0x00: "kTLVType_Method",
        0x01: "kTLVType_Identifier",
        0x02: "kTLVType_Salt",
        0x03: "kTLVType_PublicKey",
        0x04: "kTLVType_Proof",
        0x05: "kTLVType_EncryptedData",
        0x06: "kTLVType_State",
        0x07: "kTLVType_Error",
        0x09: "kTLVType_Certificate",
        0x0A: "kTLVType_Signature",
        0x13: "kTLVType_Flags",
    }

    def parse_tlv8_schema(buf: bytes) -> list[str]:
        out: list[str] = []
        pos = 0
        while pos + 2 <= len(buf):
            tag = buf[pos]
            tlen = buf[pos + 1]
            pos += 2
            if pos + tlen > len(buf):
                out.append(f"tag=0x{tag:02x}(trunc:{tlen})")
                break
            val = buf[pos : pos + tlen]
            pos += tlen
            name = TLV_TAGS.get(tag, f"tag=0x{tag:02x}")
            if tag == 0x06 and tlen == 1:
                out.append(f"{name}=M{val[0]}")
            elif tag == 0x13 and 1 <= tlen <= 4:
                out.append(f"{name}={int.from_bytes(val, 'little')}")
            else:
                out.append(f"{name}[{tlen}]")
        return out

    def parse_opack_pd(body: bytes) -> list[str] | None:
        # CLink frames observed carry a 4B inner framing header + OPACK dict {'_pd': bytes}
        idx = body.find(b"\x43_pd")
        if idx < 0:
            return None
        pos = idx + 4
        if pos >= len(body):
            return None
        tag = body[pos]
        pos += 1
        if 0x70 <= tag <= 0x8F:
            blen = tag - 0x70
        elif tag == 0x91 and pos < len(body):
            blen = body[pos]
            pos += 1
        elif tag == 0x92 and pos + 2 <= len(body):
            blen = struct.unpack_from("<H", body, pos)[0]
            pos += 2
        else:
            return [f"opack_pd_tag=0x{tag:02x}"]
        return parse_tlv8_schema(body[pos : pos + blen])

    frames: list[dict] = []
    for rec_idx, direction, handle, cid, pdu in l2cap_pdus:
        if cid not in clink_cids or len(pdu) < 4:
            continue
        # ERTM control byte bit 0 == 0 => I-frame (16-bit enhanced/extended or 8-bit header + 2B FCS)
        ctrl = pdu[0]
        if (ctrl & 0x01) != 0:
            continue
        schema = parse_opack_pd(pdu)
        frames.append({
            "rec": rec_idx,
            "dir": direction,
            "handle": handle,
            "cid": cid,
            "pdu_len": len(pdu),
            "tlv8": schema or ["non_opack_pd"],
        })
    return frames


def parse_ike_message(data: bytes) -> dict:
    """
    Parse the 28-byte IKEv2 fixed header (RFC 7296 §3.1) and walk the outer
    cleartext generic payload header chain (§3.2), stopping at Next Payload == 0
    or immediately after recording SK (46) / SKF (53).
    """
    if len(data) < 28:
        raise ValueError(f"IKEv2 message too short: {len(data)} < 28")

    init_spi, resp_spi, next_payload, version, exch_type, flags, msg_id, length = struct.unpack_from(
        ">8s8sBBBBII", data, 0
    )
    end = min(len(data), length)
    payloads: list[dict] = []
    offset = 28
    cur_type = next_payload
    truncated = len(data) < length
    parse_error: str | None = None

    while cur_type != 0:
        if offset + 4 > end:
            truncated = True
            parse_error = f"truncated generic payload header at offset {offset}"
            break
        np_next, crit_res, plen = struct.unpack_from(">BBH", data, offset)
        critical = bool(crit_res & 0x80)
        name = IKE_PAYLOAD_TYPES.get(cur_type, f"UNKNOWN_{cur_type}")
        if plen < 4:
            parse_error = f"invalid payload length {plen} < 4 at offset {offset}"
            break
        if offset + plen > end:
            truncated = True
            payloads.append({
                "type": cur_type,
                "name": name,
                "length": plen,
                "critical": critical,
                "offset": offset,
                "truncated": True,
            })
            break
        info: dict = {
            "type": cur_type,
            "name": name,
            "length": plen,
            "critical": critical,
            "offset": offset,
            "truncated": False,
        }
        if cur_type == 41 and plen >= 8:
            _, nspilen, ntype = struct.unpack_from(">BBH", data, offset + 4)
            info["notify_type"] = ntype
            info["notify_data_len"] = plen - 8 - nspilen
        elif cur_type == 34 and plen >= 8:
            dh_group, _ = struct.unpack_from(">HH", data, offset + 4)
            info["dh_group"] = dh_group
            info["ke_data_len"] = plen - 8
        payloads.append(info)
        offset += plen
        if cur_type in (46, 53):
            break
        cur_type = np_next

    return {
        "responder_spi_zero": resp_spi == b"\x00" * 8,
        "major_version": (version >> 4) & 0x0F,
        "minor_version": version & 0x0F,
        "exchange_type": exch_type,
        "exchange_name": IKE_EXCHANGE_TYPES.get(exch_type, f"UNKNOWN_{exch_type}"),
        "flags_raw": f"0x{flags:02x}",
        "is_initiator": bool(flags & 0x08),
        "is_version_flag": bool(flags & 0x10),
        "is_response": bool(flags & 0x20),
        "message_id": msg_id,
        "header_length": length,
        "actual_length": len(data),
        "payloads": payloads,
        "parsed_bytes": offset,
        "truncated": truncated,
        "error": parse_error,
    }


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print("usage: python3 ike_coc.py <capture.pklg> [handle_hex]", file=sys.stderr)
        return 2
    path = argv[1]
    want_h = int(argv[2], 16) if len(argv) >= 3 else None

    pdus = [
        (rec_idx, direction, handle, cid, pdu)
        for rec_idx, _ts, direction, handle, cid, pdu in iter_l2cap_pdus(path)
        if want_h is None or handle == want_h
    ]

    sig_channels, sig_events = decode_l2cap_signaling_channels(pdus)
    btcl_channels = decode_btcl_pipe_channels(pdus)
    btcl_ctrl = decode_btcl_control_events(pdus)

    print(f"SIG CID 0x0005 channels={len(sig_channels)} events={len(sig_events)}")
    for ch in sig_channels:
        print(f"  {ch}")
    print(f"BT_CL CID 0x003a services={len(btcl_channels)} ctrl_events={len(btcl_ctrl)}")
    for ev in btcl_ctrl:
        print(f"  rec={ev['rec']:5d} {ev['dir']} h=0x{ev['handle']:03x} {ev['kind']}")
    for ch in btcl_channels:
        print(
            f"  h=0x{ch['handle']:03x} svc=0x{ch['svc_id']:02x} init={ch['initiator_dir']}(op=0x{ch['reg_opcode']:02x}) "
            f"ack={ch['accept_dir'] or '-'} type={ch['service_type']} flags={ch['flags']} {ch['name']:32s} "
            f"rx=0x{ch['rx_cid'] or 0:04x} tx=0x{ch['tx_cid'] or 0:04x} "
            f"recs={ch['open_rec']}..{ch['close_rec']}"
        )

    clink_cids = {
        c
        for ch in btcl_channels
        if ch["name"] in ("CLink", "CLinkHP")
        for c in (ch["rx_cid"], ch["tx_cid"])
        if c
    }
    if clink_cids:
        clink_frames = summarize_clink_opack_tlv8(pdus, clink_cids)
        print(f"CLink OPACK/TLV8 frames={len(clink_frames)} cids={[hex(c) for c in sorted(clink_cids)]}:")
        for fr in clink_frames:
            print(
                f"  rec={fr['rec']:5d} {fr['dir']} h=0x{fr['handle']:03x} cid=0x{fr['cid']:04x} "
                f"len={fr['pdu_len']:3d} tlv8={fr['tlv8']}"
            )

    terminus_cids = {
        c
        for ch in btcl_channels
        if "terminusLink" in ch["name"]
        for c in (ch["rx_cid"], ch["tx_cid"])
        if c
    }
    print(f"IKEv2 envelopes on terminusLink CIDs {[hex(c) for c in sorted(terminus_cids)]}:")
    for rec_idx, direction, handle, cid, pdu in pdus:
        if cid not in terminus_cids or len(pdu) < 33 or pdu[2] != 0x04:
            continue
        inner = pdu[5:]
        if len(inner) >= 28 and inner[17] == 0x20:
            ike = parse_ike_message(inner)
            chain = " ".join(f"{p['name']}({p['length']})" for p in ike["payloads"])
            print(
                f"  rec={rec_idx:5d} {direction} h=0x{handle:03x} cid=0x{cid:04x} "
                f"{ike['exchange_name']:13s} I={int(ike['is_initiator'])} R={int(ike['is_response'])} "
                f"id={ike['message_id']:2d} "
                f"len={ike['header_length']:3d} [{chain}]"
            )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
