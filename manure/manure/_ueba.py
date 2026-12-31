"""Compact Baboon UEBA runtime for the types in Manure's generated stdlib bridge."""
from dataclasses import fields
from enum import Enum
import math
import struct
from types import MappingProxyType, UnionType
from typing import NewType, Union, get_args, get_origin, get_type_hints
from uuid import UUID

UEBA_MEDIA_TYPE = "application/x-baboon-ueba"
Int32 = NewType("Int32", int)
Int64 = NewType("Int64", int)


class ProtocolError(ValueError):
    def __init__(self):
        super().__init__("invalid current-protocol envelope")


def records(*products):
    """Resolve only the generated products, once, in schema field order."""
    def layout(product):
        hints = get_type_hints(product)
        return tuple((f.name, hints[f.name]) for f in fields(product))
    return MappingProxyType({product: layout(product) for product in products})


class _Writer:
    def __init__(self, products, variants):
        self.out = bytearray()
        self.products = products
        self.variants = variants

    def write(self, t, v):
        out = self.out
        origin = get_origin(t)
        if origin is UnionType or origin is Union:
            out.append(int(v is not None))
            if v is not None:
                self.write(get_args(t)[0], v)
        elif origin is list:
            if type(v) is not list:
                raise ProtocolError()
            out.extend(struct.pack('<i', len(v)))
            element = get_args(t)[0]
            for item in v:
                self.write(element, item)
        elif t is Int32 or t is Int64:
            if type(v) is not int:
                raise ProtocolError()
            out.extend(struct.pack('<i' if t is Int32 else '<q', v))
        elif t is float:
            if type(v) not in (int, float) or not math.isfinite(v):
                raise ProtocolError()
            out.extend(struct.pack('<d', v))
        elif t in self.variants:
            out.append(self.variants[t].index(type(v)))
            self.write(type(v), v)
        elif type(v) is not t:
            raise ProtocolError()
        elif t is str:
            data = v.encode('utf-8')
            length = len(data)
            if length > 0x7fffffff:
                raise ProtocolError()
            while length >= 128:
                out.append((length & 127) | 128)
                length >>= 7
            out.append(length)
            out.extend(data)
        elif t is UUID:
            out.extend(v.bytes_le)  # Baboon uses the mixed-endian .NET GUID layout.
        elif t is bool:
            out.append(int(v))
        elif issubclass(t, Enum):
            out.append(tuple(t).index(v))
        else:
            out.append(0)  # compact product header, including empty ADT members
            for name, field_type in self.products[t]:
                self.write(field_type, getattr(v, name))


def encode(value, products, variants) -> bytes:
    writer = _Writer(products, variants)
    try:
        writer.write(type(value), value)
        return bytes(writer.out)
    except (ValueError, KeyError, TypeError, AttributeError, OverflowError, RecursionError, struct.error):
        raise ProtocolError() from None


class _Reader:
    def __init__(self, data: bytes, products, variants):
        self.data = data
        self.pos = 0
        self.products = products
        self.variants = variants

    def take(self, n: int) -> bytes:
        start = self.pos
        if n < 0 or n > len(self.data) - start:
            raise ProtocolError()
        self.pos += n
        return self.data[start:self.pos]

    def byte(self) -> int:
        tag = self.data[self.pos]
        self.pos += 1
        return tag

    def flag(self) -> bool:
        value = self.byte()
        if value > 1:
            raise ProtocolError()
        return value == 1

    def string(self) -> str:
        length = 0
        for shift in range(0, 29, 7):
            part = self.byte()
            if (shift and part == 0) or (shift == 28 and part > 7):
                raise ProtocolError()  # non-minimal or larger than a signed i32
            length |= (part & 127) << shift
            if part < 128:
                return self.take(length).decode('utf-8')
        raise ProtocolError()

    def read(self, t):
        origin = get_origin(t)
        if origin is UnionType or origin is Union:
            return self.read(get_args(t)[0]) if self.flag() else None
        if origin is list:
            count, = struct.unpack('<i', self.take(4))
            # Even an empty record or string consumes a byte. Never preallocate from a wire count.
            if count < 0 or count > len(self.data) - self.pos:
                raise ProtocolError()
            element = get_args(t)[0]
            return [self.read(element) for _ in range(count)]
        if t is Int32:
            return struct.unpack('<i', self.take(4))[0]
        if t is Int64:
            return struct.unpack('<q', self.take(8))[0]
        if t is float:
            number, = struct.unpack('<d', self.take(8))
            if not math.isfinite(number):
                raise ProtocolError()
            return number
        if t is str:
            return self.string()
        if t is UUID:
            return UUID(bytes_le=self.take(16))
        if t is bool:
            return self.flag()
        if t in self.variants:
            return self.read(self.variants[t][self.byte()])
        if issubclass(t, Enum):
            return tuple(t)[self.byte()]
        if self.byte() != 0:
            raise ProtocolError()
        return t(*(self.read(field_type) for _, field_type in self.products[t]))


def decode(expected, payload: bytes, products, variants):
    if type(payload) is not bytes:
        raise ProtocolError()
    reader = _Reader(payload, products, variants)
    try:
        result = reader.read(expected)
        if reader.pos != len(payload):
            raise ProtocolError()
        return result
    except (ValueError, IndexError, KeyError, TypeError, RecursionError, struct.error):
        raise ProtocolError() from None
