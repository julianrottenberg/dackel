#!/usr/bin/env python3
"""Runs a command with no network but loopback (docs/app/rules.md, SUP-1 and SUP-6).

  python3 -I tools/offline.py <command> [argument]...

The command gets a network namespace of its own, made inside a user namespace, so no root is needed.
Where the system does not allow that, this fails; it never runs the command with the network on.
"""
import fcntl
import os
import socket
import struct
import sys

SIOCGIFFLAGS, SIOCSIFFLAGS, IFF_UP = 0x8913, 0x8914, 0x1


def write(path, text):
    with open(path, "w", encoding="ascii") as file:
        file.write(text)


def main(command):
    if not command:
        print(__doc__, file=sys.stderr)
        return 2
    uid, gid = os.getuid(), os.getgid()
    os.unshare(os.CLONE_NEWUSER | os.CLONE_NEWNET)
    write("/proc/self/setgroups", "deny")
    write("/proc/self/uid_map", f"{uid} {uid} 1")
    write("/proc/self/gid_map", f"{gid} {gid} 1")
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        request = struct.pack("16sh14x", b"lo", 0)
        flags = struct.unpack("16sh14x", fcntl.ioctl(sock, SIOCGIFFLAGS, request))[1]
        fcntl.ioctl(sock, SIOCSIFFLAGS, struct.pack("16sh14x", b"lo", flags | IFF_UP))
    names = [name for _, name in socket.if_nameindex()]
    if names != ["lo"]:
        print(f"offline.py: interfaces left: {names}", file=sys.stderr)
        return 1
    os.execvp(command[0], command)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
