# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

"""Generate one disposable bcrypt fixture. Never use this test cost for real passwords."""

import base64
import math
import secrets
import struct


def initial_words():
    # Blowfish starts with 1042 words from the fractional part of pi. Compute them
    # once with the Gauss-Legendre iteration instead of keeping a large table.
    size = 1042 * 32
    unit = 1 << (size + 128)
    a, b, t = unit, math.isqrt(unit * unit // 2), unit // 4
    for i in range(16):
        mean = (a + b) // 2
        t -= ((a - mean) ** 2 << i) // unit
        a, b = mean, math.isqrt(a * b)
    fraction = ((a + b) ** 2 // (4 * t) - 3 * unit) >> 128
    return list(struct.unpack('>1042I', fraction.to_bytes(size // 8, 'big')))


def encode(data):
    alphabet = bytes.maketrans(b'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/',
                               b'./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789')
    return base64.b64encode(data).translate(alphabet).rstrip(b'=')


def fixture():
    password = secrets.token_hex(20)
    salt = secrets.token_bytes(16)
    state = initial_words()

    def encrypt(left, right):
        for i in range(16):
            left ^= state[i]
            f = state[18 + (left >> 24)] + state[274 + ((left >> 16) & 255)]
            f ^= state[530 + ((left >> 8) & 255)]
            f += state[786 + (left & 255)]
            left, right = right ^ (f & 0xffffffff), left
        return right ^ state[17], left ^ state[16]

    def expand(key, data=(0, 0, 0, 0)):
        for i, word in enumerate(struct.unpack('>18I', (key * 5)[:72])):
            state[i] ^= word
        left = right = 0
        for i in range(0, len(state), 2):
            left, right = encrypt(left ^ data[i % 4], right ^ data[i % 4 + 1])
            state[i], state[i + 1] = left, right

    key = password.encode() + b'\0'
    expand(key, struct.unpack('>4I', salt))
    for _ in range(1 << 5):
        expand(key)
        expand(salt)
    blocks = bytearray()
    for left, right in struct.iter_unpack('>2I', b'OrpheanBeholderScryDoubt'):
        for _ in range(64):
            left, right = encrypt(left, right)
        blocks.extend(struct.pack('>2I', left, right))
    return password, b'$2y$05$' + encode(salt) + encode(blocks[:23])
