"""Identify physical controllers by labelled button presses in two SDL backends.

Run from a terminal: python tools/controller_identify.py
Press one controller's face button three times, then Enter to advance A -> B -> C.
For chat-assisted use, edit OUTPUT/label.txt to A, B, C, or STOP instead of Enter.
Uses only Python's standard library and the checkout's bundled SDL3.dll.
"""

import argparse
import ctypes as C
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import queue
import subprocess
import sys
import threading
import time


class Guid(C.Structure):
    _fields_ = [("data", C.c_ubyte * 16)]


def timestamp():
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds")


def write_json(path, value):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    temporary.replace(path)


def worker(args):
    """Each backend owns a separate process, SDL instance, and open handles."""
    sdl = C.CDLL(str(args.dll))

    def bind(name, result, *parameters):
        function = getattr(sdl, name)
        function.restype, function.argtypes = result, parameters
        return function

    def text(value):
        return value.decode("utf-8", "replace") if value is not None else None

    def emit(kind, **details):
        print(json.dumps({"time": timestamp(), "mode": args.worker, "kind": kind, **details}), flush=True)

    hint = bind("SDL_SetHint", C.c_bool, C.c_char_p, C.c_char_p)
    priority_hint = bind("SDL_SetHintWithPriority", C.c_bool, C.c_char_p, C.c_char_p, C.c_int)
    get_hint = bind("SDL_GetHint", C.c_char_p, C.c_char_p)
    init = bind("SDL_Init", C.c_bool, C.c_uint32)
    quit_sdl = bind("SDL_Quit", None)
    error = bind("SDL_GetError", C.c_char_p)
    pump = bind("SDL_PumpEvents", None)
    flush_events = bind("SDL_FlushEvents", None, C.c_uint32, C.c_uint32)
    get_ids = bind("SDL_GetJoysticks", C.POINTER(C.c_uint32), C.POINTER(C.c_int))
    free = bind("SDL_free", None, C.c_void_p)
    open_joystick = bind("SDL_OpenJoystick", C.c_void_p, C.c_uint32)
    close = bind("SDL_CloseJoystick", None, C.c_void_p)
    get_name = bind("SDL_GetJoystickNameForID", C.c_char_p, C.c_uint32)
    get_path = bind("SDL_GetJoystickPathForID", C.c_char_p, C.c_uint32)
    get_guid = bind("SDL_GetJoystickGUIDForID", Guid, C.c_uint32)
    get_vendor = bind("SDL_GetJoystickVendorForID", C.c_uint16, C.c_uint32)
    get_product = bind("SDL_GetJoystickProductForID", C.c_uint16, C.c_uint32)
    get_serial = bind("SDL_GetJoystickSerial", C.c_char_p, C.c_void_p)
    button_count = bind("SDL_GetNumJoystickButtons", C.c_int, C.c_void_p)
    get_button = bind("SDL_GetJoystickButton", C.c_bool, C.c_void_p, C.c_int)
    connected = bind("SDL_JoystickConnected", C.c_bool, C.c_void_p)
    hints = {
        "SDL_JOYSTICK_GAMEINPUT": "0" if args.worker == "current" else "1",
        "SDL_JOYSTICK_HIDAPI": "1",
        "SDL_JOYSTICK_ENHANCED_REPORTS": "1",
        "SDL_JOYSTICK_HIDAPI_STEAM": "1",
        "SDL_JOYSTICK_ROG_CHAKRAM": "1",
        "SDL_JOYSTICK_ALLOW_BACKGROUND_EVENTS": "1",
        "SDL_JOYSTICK_LINUX_DEADZONES": "1",
    }
    if args.worker == "current":
        hints["SDL_JOYSTICK_GAMEINPUT_RAW"] = "0"
    for key, value in hints.items():
        hint(key.encode(), value.encode())
    priority_hint(b"SDL_GAMECONTROLLER_IGNORE_DEVICES", b"", 2)
    bind("SDL_unsetenv_unsafe", C.c_int, C.c_char_p)(b"SDL_GAMECONTROLLER_ALLOW_STEAM_VIRTUAL_GAMEPAD")
    if not init(0x200 | 0x2000 | 0x4000):
        raise RuntimeError(text(error()))

    devices = {}
    try:
        emit("ready", version=bind("SDL_GetVersion", C.c_int)(),
             revision=text(bind("SDL_GetRevision", C.c_char_p)()),
             hints={key: text(get_hint(key.encode())) for key in hints})
        next_scan = 0
        while not args.stop_file.exists():
            pump()
            # Button states are sampled below; discard only this probe's event queue.
            flush_events(0, 0xFFFF)
            if time.monotonic() >= next_scan:
                count = C.c_int()
                array = get_ids(C.byref(count))
                if not array:
                    raise RuntimeError("SDL_GetJoysticks: " + str(text(error())))
                ids = list(array[:count.value])
                free(array)
                for jid in list(devices):
                    if jid not in ids:
                        device = devices.pop(jid)
                        emit("removed", device=device["info"])
                        close(device["handle"])
                for jid in ids:
                    if jid in devices:
                        continue
                    handle = open_joystick(jid)
                    if not handle:
                        emit("open_error", id=jid, error=text(error()))
                        continue
                    raw_guid = bytes(get_guid(jid).data)
                    info = {
                        "id": jid, "name": text(get_name(jid)), "path": text(get_path(jid)),
                        "vendor": f"{get_vendor(jid):04x}", "product": f"{get_product(jid):04x}",
                        "guid": raw_guid.hex(), "driver": chr(raw_guid[14]),
                        "serial": text(get_serial(handle)), "button_count": button_count(handle),
                    }
                    states = [get_button(handle, index) for index in range(info["button_count"])]
                    devices[jid] = {"handle": handle, "info": info, "states": states}
                    emit("added", device=info, initially_held=[i for i, down in enumerate(states) if down])
                next_scan = time.monotonic() + 0.25

            for device in devices.values():
                if not connected(device["handle"]):
                    continue
                states = device["states"]
                for index, previous in enumerate(states):
                    down = get_button(device["handle"], index)
                    if down != previous:
                        emit("button", device=device["info"], button=index, down=down)
                        states[index] = down
            time.sleep(0.01)
    finally:
        for device in devices.values():
            close(device["handle"])
        quit_sdl()


def stream_events(process, mode, events):
    for line in process.stdout:
        try:
            events.put(json.loads(line))
        except json.JSONDecodeError:
            events.put({"kind": "worker_error", "mode": mode, "error": line.rstrip()})
    events.put({"kind": "exited", "mode": mode, "returncode": process.wait()})


def console_commands(events):
    for line in sys.stdin:
        events.put({"kind": "command", "value": line.strip().upper()})


def summarize(report):
    """Describe observed responses without assuming one SDL entry is one handset."""
    seen_by_label = {}
    result = {}
    for label in ("A", "B", "C"):
        result[label] = {}
        for mode in ("current", "gameinput"):
            responses = list(report["responses"][label][mode].values())
            for response in responses:
                key = (mode, response["device"]["id"])
                seen_by_label.setdefault(key, set()).add(label)
            result[label][mode] = {
                "responding_entries": len(responses),
                "status": "no_button_evidence" if not responses else "button_evidence_recorded",
                "devices": responses,
            }
    shared = [{"mode": mode, "id": jid, "labels": sorted(labels)}
              for (mode, jid), labels in seen_by_label.items() if len(labels) > 1]
    return {"labels": result, "entries_seen_under_multiple_labels": shared,
            "note": "Labels are assigned by the operator. Multiple entries responding to one label may be aliases; entries shared across labels need investigation. No response does not prove a handset is powered off."}


def collect(args):
    args.output.mkdir(parents=True, exist_ok=False)
    label_file = args.output / "label.txt"
    stop_file = args.output / "stop"
    label_file.write_text("A\n", encoding="utf-8")
    report = {
        "started_at": timestamp(), "native_library": str(args.dll),
        "native_sha256": hashlib.sha256(args.dll.read_bytes()).hexdigest(),
        "label": "A", "workers": {}, "devices": {"current": {}, "gameinput": {}},
        "responses": {label: {"current": {}, "gameinput": {}} for label in ("A", "B", "C")},
        "errors": [],
    }
    events = queue.Queue()
    processes = []
    label = "A"
    label_history = [(report["started_at"], label)]
    deadline = time.monotonic() + args.duration

    def save():
        report["updated_at"] = timestamp()
        report["summary"] = summarize(report)
        write_json(args.output / "report.json", report)

    def prompt():
        print(f"\nLABEL {label}: use ONLY controller {label}; press and release a face button 3 times.", flush=True)
        print("Then put it down. Press Enter for next label; type Q + Enter to stop.", flush=True)

    try:
        with (args.output / "events.jsonl").open("a", encoding="utf-8", buffering=1) as log:
            for mode in ("current", "gameinput"):
                command = [sys.executable, "-u", str(Path(__file__).resolve()), "--worker", mode,
                           "--dll", str(args.dll), "--stop-file", str(stop_file)]
                process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                           text=True, encoding="utf-8", creationflags=subprocess.CREATE_NO_WINDOW)
                processes.append(process)
                threading.Thread(target=stream_events, args=(process, mode, events), daemon=True).start()
            threading.Thread(target=console_commands, args=(events,), daemon=True).start()
            print(f"Evidence: {args.output}\nChat control: {label_file}", flush=True)
            print("Waiting for both backends. Counts are logical entries, not confirmed physical controllers.", flush=True)
            save()
            while time.monotonic() < deadline and not stop_file.exists():
                requested = label_file.read_text(encoding="utf-8-sig").strip().upper()
                if requested in ("STOP", "Q"):
                    report["stop_reason"] = "operator"
                    break
                if requested in ("A", "B", "C") and requested != label:
                    label = requested
                    report["label"] = label
                    changed_at = timestamp()
                    label_history.append((changed_at, label))
                    log.write(json.dumps({"time": changed_at, "kind": "label", "label": label}) + "\n")
                    prompt()
                    save()
                try:
                    event = events.get(timeout=0.1)
                except queue.Empty:
                    continue
                kind = event["kind"]
                if kind == "command":
                    value = event["value"]
                    if not value:
                        value = {"A": "B", "B": "C", "C": "STOP"}[label]
                    if value in ("A", "B", "C", "Q", "STOP"):
                        label_file.write_text(value + "\n", encoding="utf-8")
                    continue
                event.setdefault("time", timestamp())
                # Events already queued at a label change belong to the earlier round.
                event_label = next(previous_label for started, previous_label in reversed(label_history)
                                   if started <= event["time"])
                event["label"] = event_label
                log.write(json.dumps(event, ensure_ascii=False) + "\n")
                mode = event["mode"]
                if kind == "ready":
                    report["workers"][mode] = event
                    print(f"{mode}: SDL ready, version={event['version']}", flush=True)
                    if len(report["workers"]) == 2:
                        prompt()
                elif kind in ("added", "removed"):
                    info = event["device"]
                    report["devices"][mode][str(info["id"])] = {**info, "connected": kind == "added"}
                    print(f"{mode}: {kind} #{info['id']} {info['name']} [{info['vendor']}:{info['product']}] path={info['path']}", flush=True)
                elif kind == "button" and event["down"]:
                    info = event["device"]
                    response = report["responses"][event_label][mode].setdefault(str(info["id"]), {
                        "device": info, "presses": 0, "buttons": {}, "first_press": event["time"],
                    })
                    response["presses"] += 1
                    button = str(event["button"])
                    response["buttons"][button] = response["buttons"].get(button, 0) + 1
                    response["last_press"] = event["time"]
                    print(f"{event_label} | {mode} | #{info['id']} {info['name']} | button {button} DOWN | count={response['presses']}", flush=True)
                elif kind in ("worker_error", "open_error", "exited"):
                    report["errors"].append(event)
                    print(f"ERROR: {event}", flush=True)
                    if kind == "exited":
                        report["stop_reason"] = "worker_exited"
                        break
                save()
            report.setdefault("stop_reason", "time_limit_or_stop_file")
    except KeyboardInterrupt:
        report["stop_reason"] = "keyboard_interrupt"
    finally:
        stop_file.touch()
        for process in processes:
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=5)
        report["ended_at"] = timestamp()
        save()
        print(f"\nSaved: {args.output / 'report.json'}", flush=True)


def main():
    root = Path(__file__).resolve().parents[1]
    version = (root / "versions/current").read_text(encoding="utf-8").strip()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dll", type=Path, default=root / f"versions/{version}/build/generated-resources/sdl-natives/win32-x86-64/SDL3.dll")
    parser.add_argument("--output", type=Path, default=root / "build/diagnostics/controller-identify" / datetime.now().strftime("%Y%m%d-%H%M%S"))
    parser.add_argument("--duration", type=float, default=1800, help="Maximum session duration in seconds (default: 1800)")
    parser.add_argument("--worker", choices=["current", "gameinput"], help=argparse.SUPPRESS)
    parser.add_argument("--stop-file", type=Path, help=argparse.SUPPRESS)
    args = parser.parse_args()
    args.dll, args.output = args.dll.resolve(), args.output.resolve()
    if sys.platform != "win32":
        parser.error("This diagnostic targets the Windows SDL backends.")
    if not args.dll.is_file():
        parser.error(f"SDL native library not found: {args.dll}; provide --dll PATH")
    if args.worker:
        worker(args)
    else:
        collect(args)


if __name__ == "__main__":
    main()
